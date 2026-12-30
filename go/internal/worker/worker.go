// Package worker is a simulation worker, see docs/spec/elections.md section 10.5. Each worker is a pod of the sim-worker
// StatefulSet and finds its constituency range in sim_shards from the ordinal in its pod name. Every tick it claims its
// range's next PENDING daily task at the current epoch, with SELECT … FOR UPDATE SKIP LOCKED, and runs the task's
// steps, the population changes and nominations, in one transaction, so a failed task leaves nothing behind and can be
// run again. Between tasks it casts the simulated votes of any election that's open.
package worker

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"strconv"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/transient"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

// Task is a claimed daily task and the worker's range.
type Task struct {
	ID             int64
	Date           time.Time
	Shard          int
	Epoch          int
	Attempt        int
	Constituencies []int
	Params         map[string]any
	Config         simconfig.Config
}

// Counts are a task's totals, e.g. births, recorded in sim_tasks and summed into sim_events.
type Counts map[string]int

// Step is one part of a daily task, run in the task's transaction.
type Step struct {
	Name string
	Run  func(ctx context.Context, tx pgx.Tx, t *Task, counts Counts) error
}

// Voter casts simulated ballots in the range's open contests, called every tick, returning how many it cast.
type Voter func(ctx context.Context, shard int, constituencies []int, cfg simconfig.Config) (int, error)

// Worker runs one range's tasks.
type Worker struct {
	Pool  *pgxpool.Pool
	Log   *slog.Logger
	Shard int
	Steps []Step
	Vote  Voter
}

// TaskError is a task that failed, recorded in sim_tasks for the manager to retry, and already logged by the worker.
type TaskError struct {
	Err error
}

func (e *TaskError) Error() string { return e.Err.Error() }

func (e *TaskError) Unwrap() error { return e.Err }

// Ordinal is the number at the end of a StatefulSet pod's name, e.g. 2 for sim-worker-2.
func Ordinal(hostname string) (int, error) {
	i := strings.LastIndex(hostname, "-")
	if i < 0 {
		return 0, fmt.Errorf("%q isn't a StatefulSet pod name", hostname)
	}
	n, err := strconv.Atoi(hostname[i+1:])
	if err != nil || n < 0 {
		return 0, fmt.Errorf("%q isn't a StatefulSet pod name", hostname)
	}
	return n, nil
}

// Result is what a tick did.
type Result struct {
	Assigned bool
	Task     *Task
	Counts   Counts
	Votes    int
}

// Tick runs the next pending task, if there is one, then the voting.
func (w *Worker) Tick(ctx context.Context) (Result, error) {
	var res Result
	var ids []int32
	var epoch int
	err := w.Pool.QueryRow(ctx, "SELECT constituency_ids, epoch FROM sim_shards WHERE shard = $1", w.Shard).Scan(&ids, &epoch)
	if errors.Is(err, pgx.ErrNoRows) {
		// Not assigned a range, e.g. after the workers were scaled down and before this pod stops
		return res, nil
	}
	if err != nil {
		return res, err
	}
	res.Assigned = true
	constituencies := make([]int, len(ids))
	for i, id := range ids {
		constituencies[i] = int(id)
	}
	cfg, err := simconfig.Load(ctx, w.Pool)
	if err != nil {
		return res, err
	}
	task, err := w.claim(ctx, epoch)
	if err != nil {
		return res, fmt.Errorf("claim a task: %w", err)
	}
	if task != nil {
		task.Constituencies, task.Config = constituencies, cfg
		res.Task = task
		res.Counts, err = w.run(ctx, task)
		if err != nil {
			return res, err
		}
	}
	if w.Vote != nil && cfg.Bool("voting.enabled", true) {
		res.Votes, err = w.Vote(ctx, w.Shard, constituencies, cfg)
		if err != nil {
			return res, fmt.Errorf("voting: %w", err)
		}
	}
	return res, nil
}

// claim marks the range's earliest pending task at the epoch RUNNING and returns it, nil if there isn't one.
func (w *Worker) claim(ctx context.Context, epoch int) (*Task, error) {
	t := &Task{Shard: w.Shard, Epoch: epoch}
	var params []byte
	err := w.Pool.QueryRow(ctx, `
        UPDATE sim_tasks SET status = 'RUNNING', started_at = now(), finished_at = NULL, attempts = attempts + 1
        WHERE id = (SELECT id FROM sim_tasks WHERE shard = $1 AND epoch = $2 AND status = 'PENDING'
                    ORDER BY sim_date LIMIT 1 FOR UPDATE SKIP LOCKED)
        RETURNING id, sim_date, attempts, params`, w.Shard, epoch).Scan(&t.ID, &t.Date, &t.Attempt, &params)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(params, &t.Params); err != nil {
		t.Params = map[string]any{}
	}
	return t, nil
}

// run runs the task's steps in one transaction with the task's completion, or records the failure. A task is a trace
// of its own, with a span for each step, and the steps' queries and calls to the voters API in them.
func (w *Worker) run(ctx context.Context, t *Task) (_ Counts, err error) {
	counts := Counts{}
	started := time.Now()
	ctx, span := tracing.Tracer().Start(ctx, "daily task", trace.WithAttributes(
		attribute.Int64("sim.task.id", t.ID), attribute.String("sim.date", t.Date.Format(time.DateOnly)),
		attribute.Int("sim.shard", t.Shard), attribute.Int("sim.epoch", t.Epoch), attribute.Int("sim.attempt", t.Attempt)))
	defer func() {
		if err != nil {
			span.RecordError(err)
			span.SetStatus(codes.Error, err.Error())
		}
		span.End()
	}()
	err = pgx.BeginFunc(ctx, w.Pool, func(tx pgx.Tx) error {
		for _, s := range w.Steps {
			if err := w.step(ctx, tx, t, s, counts); err != nil {
				return fmt.Errorf("%s: %w", s.Name, err)
			}
		}
		body, _ := json.Marshal(counts)
		_, err := db.Run(ctx, tx, `UPDATE sim_tasks SET status = 'DONE', finished_at = now(), counts = $2, error = NULL WHERE id = $1`,
			t.ID, body)
		return err
	})
	if err != nil {
		// The task's changes were rolled back, the manager retries it
		if _, ferr := db.Run(context.WithoutCancel(ctx), w.Pool,
			`UPDATE sim_tasks SET status = 'FAILED', finished_at = now(), error = $2 WHERE id = $1`, t.ID, err.Error()); ferr != nil {
			w.Log.ErrorContext(ctx, "record the failure", "task", t.ID, "error", ferr)
		}
		// Transient errors, e.g. the voters API restarting, are retried for as long as they last, so they're warnings
		level := slog.LevelError
		if transient.Error(err.Error()) {
			level = slog.LevelWarn
		}
		w.Log.Log(ctx, level, "task failed", "date", t.Date.Format(time.DateOnly), "task", t.ID, "attempt", t.Attempt,
			"seconds", time.Since(started).Round(time.Millisecond).Seconds(), "transient", level == slog.LevelWarn,
			"error", err)
		return nil, &TaskError{Err: fmt.Errorf("task %d for %s: %w", t.ID, t.Date.Format(time.DateOnly), err)}
	}
	w.Log.InfoContext(ctx, "task done", "date", t.Date.Format(time.DateOnly), "attempt", t.Attempt, "seconds",
		time.Since(started).Round(time.Millisecond).Seconds(), "counts", counts)
	return counts, nil
}

// step runs one of the task's steps in its own span.
func (w *Worker) step(ctx context.Context, tx pgx.Tx, t *Task, s Step, counts Counts) error {
	ctx, span := tracing.Tracer().Start(ctx, "step "+s.Name)
	defer span.End()
	err := s.Run(ctx, tx, t, counts)
	if err != nil {
		span.RecordError(err)
		span.SetStatus(codes.Error, err.Error())
	}
	return err
}
