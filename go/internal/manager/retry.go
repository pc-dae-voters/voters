package manager

import (
	"context"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/transient"
)

// Backoffs are how long a failed task waits before it's retried, after its first, second and later attempts, so a
// short outage of the voters API or the network doesn't use up its attempts within seconds.
var Backoffs = []time.Duration{10 * time.Second, time.Minute, 5 * time.Minute}

// StopCoolDown is how long processing stays stopped on a task that failed MaxAttempts times with an error that isn't
// transient before the manager runs it again by itself, once each cool-down, so the simulation heals itself once the
// cause is fixed, e.g. by a new release or a settings change, without anyone calling POST /internal/retry.
var StopCoolDown = 30 * time.Minute

// Backoff is how long a task that has had attempts waits after its last failure before it's run again.
func Backoff(attempts int) time.Duration {
	if attempts < 1 {
		return 0
	}
	return Backoffs[min(attempts, len(Backoffs))-1]
}

// StoppedError is processing stopped on a day's tasks that failed MaxAttempts times with errors that aren't transient.
// It's a state, shown in the status, not a fault of the manager. It lasts until the tasks are retried, by the manager
// itself after StopCoolDown, or sooner through POST /internal/retry.
type StoppedError struct {
	Date    time.Time
	Failed  int
	Reason  string
	RetryAt time.Time
}

func (e *StoppedError) Error() string {
	return fmt.Sprintf("processing stopped: %d task(s) for %s failed %d times, retrying automatically at %s: %s", e.Failed,
		e.Date.Format(time.DateOnly), MaxAttempts, e.RetryAt.UTC().Format(time.TimeOnly), e.Reason)
}

// failedTask is a FAILED daily task.
type failedTask struct {
	id       int64
	shard    int
	attempts int
	finished time.Time
	err      string
}

// retryAt is when a failed task is due to run again, and whether it has stopped processing until then: it has had
// MaxAttempts and its error isn't transient, so it waits StopCoolDown. Transient errors are retried at the longest
// backoff for as long as they last.
func (t failedTask) retryAt() (time.Time, bool) {
	if t.attempts >= MaxAttempts && !transient.Error(t.err) {
		return t.finished.Add(StopCoolDown), true
	}
	return t.finished.Add(Backoff(t.attempts)), false
}

// retryDecision splits a day's failed tasks into those due to run again now, those waiting for their backoff, with
// the earliest retry, and those that have stopped processing until their cool-down ends, with the earliest end.
func retryDecision(tasks []failedTask, now time.Time) (due, waiting []failedTask, next time.Time, stopped []failedTask, resume time.Time) {
	for _, t := range tasks {
		at, stop := t.retryAt()
		switch {
		case !at.After(now):
			due = append(due, t)
		case stop:
			stopped = append(stopped, t)
			if resume.IsZero() || at.Before(resume) {
				resume = at
			}
		default:
			waiting = append(waiting, t)
			if next.IsZero() || at.Before(next) {
				next = at
			}
		}
	}
	return due, waiting, next, stopped, resume
}

// retryFailed puts the day's failed tasks that are due back to PENDING, records those waiting for their backoff in
// the status, and returns a StoppedError if any have stopped processing.
func (m *Manager) retryFailed(ctx context.Context, day time.Time) error {
	var now time.Time
	if err := m.Pool.QueryRow(ctx, "SELECT now()").Scan(&now); err != nil {
		return err
	}
	rows, err := m.Pool.Query(ctx, `
        SELECT id, shard, attempts, COALESCE(finished_at, now()), COALESCE(error, '')
        FROM sim_tasks WHERE sim_date = $1 AND kind = 'DAILY' AND status = 'FAILED' ORDER BY shard`, day)
	if err != nil {
		return err
	}
	tasks, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (failedTask, error) {
		var t failedTask
		err := row.Scan(&t.id, &t.shard, &t.attempts, &t.finished, &t.err)
		return t, err
	})
	if err != nil {
		return err
	}
	due, waiting, next, stopped, resume := retryDecision(tasks, now)
	for _, t := range due {
		n, err := db.Run(ctx, m.Pool, "UPDATE sim_tasks SET status = 'PENDING' WHERE id = $1 AND status = 'FAILED'", t.id)
		if err != nil {
			return err
		}
		if n > 0 {
			m.Log.WarnContext(ctx, "retrying task", "date", day.Format(time.DateOnly), "task", t.id, "shard", t.shard,
				"attempt", t.attempts+1, "transient", transient.Error(t.err), "afterStop", t.attempts >= MaxAttempts,
				"lastError", t.err)
		}
	}
	m.retrying = ""
	if len(waiting) > 0 {
		m.retrying = fmt.Sprintf("%d task(s) for %s failed, retrying at %s: %s", len(waiting), day.Format(time.DateOnly),
			next.UTC().Format(time.TimeOnly), waiting[0].err)
	}
	if len(stopped) > 0 {
		return &StoppedError{Date: day, Failed: len(stopped), Reason: stopped[0].err, RetryAt: resume}
	}
	return nil
}

// RetryFailed gives the failed daily tasks of the days not yet processed their attempts again and queues them now,
// clearing a processing stop, POST /internal/retry. It returns how many it queued.
func (m *Manager) RetryFailed(ctx context.Context) (int64, error) {
	n, err := db.Run(ctx, m.Pool, `
        UPDATE sim_tasks SET status = 'PENDING', attempts = 0
        WHERE kind = 'DAILY' AND status = 'FAILED'
          AND sim_date > COALESCE((SELECT processed_date FROM sim_clock WHERE id = 1), '-infinity'::date)`)
	if err != nil {
		return 0, err
	}
	if n > 0 {
		m.Log.InfoContext(ctx, "retrying failed tasks, as asked", "tasks", n)
	}
	m.wake()
	return n, nil
}
