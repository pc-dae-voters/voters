// Package manager is the simulation manager, see docs/spec/elections.md section 10.3. One replica, holding an advisory
// lock, ticks every second and:
//
//   - assigns the workers' constituency ranges, in sim_shards with a new epoch, when the worker count, the
//     constituencies or the balance of voters change, only between simulated days, and scales the worker StatefulSet
//   - runs each simulated day: a DAILY task for each worker, waiting for them all, retrying failed ones, then the steps
//     that cross ranges, sync_citizen_users and the sim_events totals, and advancing sim_clock.processed_date
//   - applies the polling-day cap, slowing the clock from 18:00 the evening before polling day until the polls close
package manager

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"math"
	"math/rand/v2"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/clock"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/shard"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
)

const (
	// MaxAttempts is how many times a day's task is run before processing stops with an error
	MaxAttempts = 3
	// Rebalance is the imbalance between ranges, largest over average, that makes the manager plan them again
	Rebalance = 1.25
	// StaleTask is how long a task can be RUNNING before it's taken to have been lost with its worker
	StaleTask = 10 * time.Minute
	// TaskWait is how long a tick waits for the workers to finish a day's tasks
	TaskWait = 2 * time.Second
	// DaysPerTick is the most days processed in one tick, so the status stays current while catching up
	DaysPerTick = 5
)

// Scaler sets the worker StatefulSet's replicas, nil outside a cluster.
type Scaler interface {
	ScaleStatefulSet(ctx context.Context, name string, replicas int) error
}

// Projector projects an election's seats from forecast settings, see /internal/projection.
type Projector func(ctx context.Context, electionID int, settings json.RawMessage) (any, error)

// Manager runs the simulation.
type Manager struct {
	Pool      *pgxpool.Pool
	Log       *slog.Logger
	Scaler    Scaler
	WorkerSet string
	Project   Projector

	mu       sync.Mutex
	status   Status
	scaled   int
	replan   bool
	reloadCh chan struct{}

	// Only used by the tick
	auto     autoscaler
	dayStart struct{ date, at time.Time }
}

// Status is the manager's state, GET /internal/status.
type Status struct {
	Leader    bool `json:"leader"`
	Epoch     int  `json:"epoch"`
	Workers   int  `json:"workers"`
	Requested int  `json:"requestedWorkers"`
	// Autoscale is whether the manager chooses the worker count, from MinWorkers to MaxWorkers, see autoscale.go
	Autoscale     bool          `json:"autoscale"`
	MinWorkers    int           `json:"minWorkers"`
	MaxWorkers    int           `json:"maxWorkers"`
	ScaleReason   string        `json:"scaleReason,omitempty"`
	DaySeconds    float64       `json:"daySeconds,omitempty"`
	SimNow        string        `json:"simNow"`
	ProcessedDate string        `json:"processedDate"`
	LagDays       int           `json:"lagDays"`
	Rate          float64       `json:"rate"`
	EffectiveRate float64       `json:"effectiveRate"`
	Paused        bool          `json:"paused"`
	CappedBy      string        `json:"cappedBy,omitempty"`
	Error         string        `json:"error,omitempty"`
	Shards        []ShardStatus `json:"shards"`
	Updated       time.Time     `json:"updated"`
}

// ShardStatus is a worker's range and its latest task.
type ShardStatus struct {
	Shard          int         `json:"shard"`
	Constituencies int         `json:"constituencies"`
	FirstID        int         `json:"firstConstituencyId"`
	LastID         int         `json:"lastConstituencyId"`
	Voters         int64       `json:"voters"`
	Task           *TaskStatus `json:"task,omitempty"`
}

// TaskStatus is a daily task's progress.
type TaskStatus struct {
	Date     string         `json:"date"`
	Status   string         `json:"status"`
	Attempts int            `json:"attempts"`
	Seconds  float64        `json:"seconds,omitempty"`
	Error    string         `json:"error,omitempty"`
	Counts   map[string]int `json:"counts,omitempty"`
}

// New is a manager, which plans the ranges at its first tick.
func New(pool *pgxpool.Pool, log *slog.Logger, scaler Scaler, workerSet string) *Manager {
	return &Manager{Pool: pool, Log: log, Scaler: scaler, WorkerSet: workerSet, replan: true, scaled: -1,
		reloadCh: make(chan struct{}, 1)}
}

// Reload asks for a tick now, with the ranges checked, after the settings change.
func (m *Manager) Reload() {
	m.mu.Lock()
	m.replan = true
	m.mu.Unlock()
	select {
	case m.reloadCh <- struct{}{}:
	default:
	}
}

// Reloaded is signalled by Reload.
func (m *Manager) Reloaded() <-chan struct{} { return m.reloadCh }

// Status is the latest status.
func (m *Manager) Status() Status {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.status
}

// SetLeader records whether this replica holds the lock.
func (m *Manager) SetLeader(leader bool) {
	m.mu.Lock()
	m.status.Leader = leader
	m.mu.Unlock()
}

// Tick does the work that's due.
func (m *Manager) Tick(ctx context.Context) error {
	cfg, err := simconfig.Load(ctx, m.Pool)
	if err != nil {
		return fmt.Errorf("read the settings: %w", err)
	}
	if err := m.cap(ctx, cfg); err != nil {
		return fmt.Errorf("polling-day cap: %w", err)
	}
	if err := m.lockForecasts(ctx); err != nil {
		return fmt.Errorf("lock forecasts: %w", err)
	}
	var processErr error
	for i := 0; i < DaysPerTick; i++ {
		more, err := m.processDay(ctx, cfg)
		if err != nil {
			processErr = err
			break
		}
		if !more {
			break
		}
	}
	m.mu.Lock()
	if processErr != nil {
		m.status.Error = processErr.Error()
	} else {
		m.status.Error = ""
	}
	m.mu.Unlock()
	if err := m.refreshStatus(ctx, cfg); err != nil {
		return err
	}
	return processErr
}

type clockRow struct {
	today, processed time.Time
	hasProcessed     bool
	rate, effective  float64
	paused           bool
}

func readClock(ctx context.Context, q db.Querier) (clockRow, error) {
	var c clockRow
	var processed *time.Time
	err := q.QueryRow(ctx, `SELECT sim_today(), processed_date, rate::float8, effective_rate::float8, paused FROM sim_clock WHERE id = 1`).
		Scan(&c.today, &processed, &c.rate, &c.effective, &c.paused)
	if processed != nil {
		c.processed, c.hasProcessed = *processed, true
	}
	return c, err
}

// processDay moves the next day's processing on, returning true if that day finished and another may be due.
func (m *Manager) processDay(ctx context.Context, cfg simconfig.Config) (bool, error) {
	c, err := readClock(ctx, m.Pool)
	if err != nil {
		return false, err
	}
	if !c.hasProcessed {
		// The simulation starts from today, it doesn't make up the past
		_, err := db.Run(ctx, m.Pool, "UPDATE sim_clock SET processed_date = sim_today() WHERE id = 1 AND processed_date IS NULL")
		return false, err
	}
	day := c.processed.AddDate(0, 0, 1)
	if day.After(c.today) {
		// Caught up, so between days: plan the ranges now if there are none, or the worker count or settings changed,
		// rather than waiting for the next day
		current, err := readShards(ctx, m.Pool)
		if err != nil {
			return false, err
		}
		m.mu.Lock()
		replan := m.replan
		m.mu.Unlock()
		if len(current) == 0 || len(current) != m.workerCount(cfg, len(current)) || replan {
			return false, m.assign(ctx, cfg)
		}
		return false, nil
	}
	var outstanding int
	if err := m.Pool.QueryRow(ctx, "SELECT count(*) FROM sim_tasks WHERE sim_date = $1 AND kind = 'DAILY'", day).Scan(&outstanding); err != nil {
		return false, err
	}
	if outstanding == 0 {
		// Between days: the ranges can change, then the day's tasks are created
		if err := m.assign(ctx, cfg); err != nil {
			return false, fmt.Errorf("assign ranges: %w", err)
		}
		if err := m.createTasks(ctx, cfg, day); err != nil {
			return false, fmt.Errorf("create tasks for %s: %w", day.Format(time.DateOnly), err)
		}
		m.dayStart.date, m.dayStart.at = day, time.Now()
	}
	// Wait a little for the workers, so catching up isn't held back by the tick
	deadline := time.Now().Add(TaskWait)
	for {
		done, err := m.checkTasks(ctx, day)
		if err != nil {
			return false, err
		}
		if done {
			if err := m.finishDay(ctx, day); err != nil {
				return true, err
			}
			m.dayDone(cfg, day, c)
			return true, nil
		}
		if time.Now().After(deadline) {
			return false, nil
		}
		select {
		case <-ctx.Done():
			return false, ctx.Err()
		case <-time.After(50 * time.Millisecond):
		}
	}
}

// voters counts each constituency's registered voters, in id order.
func voters(ctx context.Context, q db.Querier) ([]shard.Constituency, error) {
	rows, err := q.Query(ctx, `
        SELECT c.id, count(v.id) FROM constituencies c
        LEFT JOIN address_constituencies ac ON ac.constituency_id = c.id
        LEFT JOIN voters v ON v.address_id = ac.address_id
        GROUP BY c.id ORDER BY c.id`)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (shard.Constituency, error) {
		var c shard.Constituency
		err := row.Scan(&c.ID, &c.Voters)
		return c, err
	})
}

type shardRow struct {
	shard  int
	ids    []int32
	voters int64
	epoch  int
}

func readShards(ctx context.Context, q db.Querier) ([]shardRow, error) {
	rows, err := q.Query(ctx, "SELECT shard, constituency_ids, voters, epoch FROM sim_shards ORDER BY shard")
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (shardRow, error) {
		var s shardRow
		err := row.Scan(&s.shard, &s.ids, &s.voters, &s.epoch)
		return s, err
	})
}

// assign plans the ranges again if needed and scales the workers to match.
func (m *Manager) assign(ctx context.Context, cfg simconfig.Config) error {
	m.mu.Lock()
	replan := m.replan
	m.mu.Unlock()
	current, err := readShards(ctx, m.Pool)
	if err != nil {
		return err
	}
	count := m.workerCount(cfg, len(current))
	cs, err := voters(ctx, m.Pool)
	if err != nil {
		return err
	}
	plan := shard.Plan(cs, count)
	if needsPlan(current, plan, cs) || replan && !samePlan(current, plan) {
		epoch := 1
		for _, s := range current {
			epoch = max(epoch, s.epoch+1)
		}
		err := pgx.BeginFunc(ctx, m.Pool, func(tx pgx.Tx) error {
			if _, err := db.Run(ctx, tx, "DELETE FROM sim_shards"); err != nil {
				return err
			}
			for i, r := range plan {
				if _, err := db.Run(ctx, tx, "INSERT INTO sim_shards (shard, constituency_ids, voters, epoch) VALUES ($1, $2, $3, $4)",
					i, r.IDs, r.Voters, epoch); err != nil {
					return err
				}
			}
			return nil
		})
		if err != nil {
			return err
		}
		m.Log.Info("assigned ranges", "workers", len(plan), "epoch", epoch, "imbalance", math.Round(shard.Imbalance(plan)*1000)/1000)
	} else if len(current) > 0 {
		// Keep the voter counts current for the status
		for i, r := range plan {
			if i < len(current) && sameIDs(current[i].ids, r.IDs) {
				if _, err := db.Run(ctx, m.Pool, "UPDATE sim_shards SET voters = $2 WHERE shard = $1", i, r.Voters); err != nil {
					return err
				}
			}
		}
	}
	m.mu.Lock()
	m.replan = false
	m.mu.Unlock()
	return m.scale(ctx, len(plan))
}

// needsPlan is true when there are no ranges, the number differs, the constituencies differ, or they're unbalanced.
func needsPlan(current []shardRow, plan []shard.Range, cs []shard.Constituency) bool {
	if len(current) == 0 || len(current) != len(plan) {
		return true
	}
	seen := 0
	byID := map[int]int64{}
	for _, c := range cs {
		byID[c.ID] = c.Voters
	}
	ranges := make([]shard.Range, len(current))
	for i, s := range current {
		for _, id := range s.ids {
			v, ok := byID[int(id)]
			if !ok {
				return true
			}
			ranges[i].Voters += v
			seen++
		}
	}
	return seen != len(cs) || shard.Imbalance(ranges) > Rebalance
}

func samePlan(current []shardRow, plan []shard.Range) bool {
	if len(current) != len(plan) {
		return false
	}
	for i := range plan {
		if !sameIDs(current[i].ids, plan[i].IDs) {
			return false
		}
	}
	return true
}

func sameIDs(a []int32, b []int) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if int(a[i]) != b[i] {
			return false
		}
	}
	return true
}

func (m *Manager) scale(ctx context.Context, replicas int) error {
	if m.Scaler == nil || m.scaled == replicas {
		return nil
	}
	if err := m.Scaler.ScaleStatefulSet(ctx, m.WorkerSet, replicas); err != nil {
		return err
	}
	m.Log.Info("scaled the workers", "statefulset", m.WorkerSet, "replicas", replicas)
	m.scaled = replicas
	return nil
}

// createTasks adds the day's task for each range, with its share of the country's immigrants.
func (m *Manager) createTasks(ctx context.Context, cfg simconfig.Config, day time.Time) error {
	shards, err := readShards(ctx, m.Pool)
	if err != nil {
		return err
	}
	var total int64
	for _, s := range shards {
		total += s.voters
	}
	// Immigrants a day, per thousand of the population a year, rounded at random so small populations get some
	perDay := float64(total) * cfg.Float("immigration.perThousand", 5) / 1000 / 365
	r := rand.New(rand.NewPCG(uint64(day.Unix()), 0x696d6d69))
	for _, s := range shards {
		share := 0.0
		if total > 0 {
			share = perDay * float64(s.voters) / float64(total)
		}
		immigrants := int(share)
		if r.Float64() < share-float64(immigrants) {
			immigrants++
		}
		params, _ := json.Marshal(map[string]any{"immigrants": immigrants})
		if _, err := db.Run(ctx, m.Pool, `
            INSERT INTO sim_tasks (sim_date, shard, epoch, kind, params) VALUES ($1, $2, $3, 'DAILY', $4)
            ON CONFLICT (sim_date, shard, kind, epoch) DO NOTHING`, day, s.shard, s.epoch, params); err != nil {
			return err
		}
	}
	return nil
}

// checkTasks retries failed and lost tasks, and returns true when all the day's tasks are done.
func (m *Manager) checkTasks(ctx context.Context, day time.Time) (bool, error) {
	if _, err := db.Run(ctx, m.Pool, `
        UPDATE sim_tasks SET status = 'PENDING', error = COALESCE(error, 'lost with its worker')
        WHERE sim_date = $1 AND status = 'RUNNING' AND started_at < now() - $2::interval`, day, StaleTask.String()); err != nil {
		return false, err
	}
	if _, err := db.Run(ctx, m.Pool, `
        UPDATE sim_tasks SET status = 'PENDING' WHERE sim_date = $1 AND status = 'FAILED' AND attempts < $2`, day, MaxAttempts); err != nil {
		return false, err
	}
	var pending, failed int
	var lastError *string
	if err := m.Pool.QueryRow(ctx, `
        SELECT count(*) FILTER (WHERE status <> 'DONE'), count(*) FILTER (WHERE status = 'FAILED'),
               max(error) FILTER (WHERE status = 'FAILED')
        FROM sim_tasks WHERE sim_date = $1 AND kind = 'DAILY'`, day).Scan(&pending, &failed, &lastError); err != nil {
		return false, err
	}
	if failed > 0 {
		reason := ""
		if lastError != nil {
			reason = *lastError
		}
		return false, fmt.Errorf("processing stopped: %d task(s) for %s failed %d times: %s", failed, day.Format(time.DateOnly), MaxAttempts, reason)
	}
	return pending == 0, nil
}

// finishDay runs the steps that cross ranges and records the day as processed.
func (m *Manager) finishDay(ctx context.Context, day time.Time) error {
	return pgx.BeginFunc(ctx, m.Pool, func(tx pgx.Tx) error {
		var processed *time.Time
		if err := tx.QueryRow(ctx, "SELECT processed_date FROM sim_clock WHERE id = 1 FOR UPDATE").Scan(&processed); err != nil {
			return err
		}
		if processed == nil || !processed.Before(day) {
			return nil
		}
		totals := map[string]int64{}
		rows, err := tx.Query(ctx, "SELECT counts FROM sim_tasks WHERE sim_date = $1 AND kind = 'DAILY' AND counts IS NOT NULL", day)
		if err != nil {
			return err
		}
		counts, err := pgx.CollectRows(rows, pgx.RowTo[map[string]int64])
		if err != nil {
			return err
		}
		for _, c := range counts {
			for k, v := range c {
				totals[k] += v
			}
		}
		var added, removed int64
		if err := tx.QueryRow(ctx, "SELECT added, removed FROM sync_citizen_users(4)").Scan(&added, &removed); err != nil {
			return fmt.Errorf("sync_citizen_users: %w", err)
		}
		totals["usersAdded"] += added
		totals["usersRemoved"] += removed
		body, _ := json.Marshal(totals)
		if _, err := db.Run(ctx, tx, `
            INSERT INTO sim_events (sim_date, counts) VALUES ($1, $2)
            ON CONFLICT (sim_date) DO UPDATE SET counts = EXCLUDED.counts, processed_at = clock_timestamp()`, day, body); err != nil {
			return err
		}
		if _, err := db.Run(ctx, tx, "UPDATE sim_clock SET processed_date = $1 WHERE id = 1", day); err != nil {
			return err
		}
		// Keep a week of tasks for the status
		if _, err := db.Run(ctx, tx, "DELETE FROM sim_tasks WHERE sim_date < $1::date - 7", day); err != nil {
			return err
		}
		m.Log.Info("processed", "date", day.Format(time.DateOnly), "counts", totals)
		return nil
	})
}

// lockForecasts locks the forecasts of elections whose polling day has started, so the voting follows the saved one.
func (m *Manager) lockForecasts(ctx context.Context) error {
	n, err := db.Run(ctx, m.Pool, `
        UPDATE sim_election_settings s SET locked = true, updated = clock_timestamp()
        FROM elections e
        WHERE e.id = s.election_id AND NOT s.locked AND (e.status <> 'SCHEDULED' OR e.election_date <= sim_today())`)
	if n > 0 {
		m.Log.Info("forecasts locked", "elections", n)
	}
	return err
}

// cap slows the clock to pollingDayMaxRate from 18:00 the evening before polling day until the polls close (D6), and
// holds it at real time until the day before polling day is processed.
func (m *Manager) cap(ctx context.Context, cfg simconfig.Config) error {
	c, err := readClock(ctx, m.Pool)
	if err != nil {
		return err
	}
	maxRate := min(max(cfg.Float("pollingDayMaxRate", 24), 1), 1440)
	var name string
	var pollingDay time.Time
	err = m.Pool.QueryRow(ctx, `
        SELECT name, election_date FROM elections WHERE status IN ('SCHEDULED', 'OPEN')
          AND sim_now() >= election_date - INTERVAL '6 hours' ORDER BY election_date, id LIMIT 1`).Scan(&name, &pollingDay)
	if err != nil && !errors.Is(err, pgx.ErrNoRows) {
		return err
	}
	want := c.rate
	cappedBy := ""
	switch {
	case name != "" && (!c.hasProcessed || c.processed.Before(pollingDay.AddDate(0, 0, -1))):
		// Votes are cast only once the day before polling day is processed: hold the clock at real time until it is,
		// so the polls don't close before anyone could vote
		want, cappedBy = 1, name+" (waiting for the day before polling day to be processed)"
	case name != "" && c.rate > maxRate:
		want, cappedBy = maxRate, name
	}
	m.mu.Lock()
	m.status.CappedBy = cappedBy
	m.mu.Unlock()
	if math.Abs(want-c.effective) < 1e-9 {
		return nil
	}
	if _, err := db.Run(ctx, m.Pool, "SELECT sim_set_clock(NULL, $1::numeric, NULL)", want); err != nil {
		return err
	}
	m.Log.Info("clock rate", "effectiveRate", want, "cappedBy", cappedBy)
	return nil
}

func (m *Manager) refreshStatus(ctx context.Context, cfg simconfig.Config) error {
	c, err := readClock(ctx, m.Pool)
	if err != nil {
		return err
	}
	now, err := clock.Now(ctx, m.Pool)
	if err != nil {
		return err
	}
	shards, err := readShards(ctx, m.Pool)
	if err != nil {
		return err
	}
	tasks := map[int]*TaskStatus{}
	rows, err := m.Pool.Query(ctx, `
        SELECT DISTINCT ON (shard) shard, sim_date, status, attempts,
               EXTRACT(EPOCH FROM (COALESCE(finished_at, now()) - started_at))::float8, error, counts
        FROM sim_tasks WHERE kind = 'DAILY' ORDER BY shard, sim_date DESC, epoch DESC`)
	if err != nil {
		return err
	}
	for rows.Next() {
		var s int
		var t TaskStatus
		var date time.Time
		var seconds *float64
		var errText *string
		if err := rows.Scan(&s, &date, &t.Status, &t.Attempts, &seconds, &errText, &t.Counts); err != nil {
			rows.Close()
			return err
		}
		t.Date = date.Format(time.DateOnly)
		if seconds != nil {
			t.Seconds = math.Round(*seconds*1000) / 1000
		}
		if errText != nil {
			t.Error = *errText
		}
		tasks[s] = &t
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	m.mu.Lock()
	defer m.mu.Unlock()
	st := &m.status
	st.SimNow = now.Format("2006-01-02T15:04:05")
	st.Rate, st.EffectiveRate, st.Paused = c.rate, c.effective, c.paused
	st.Requested = m.workerCount(cfg, len(shards))
	_, fixed := fixedWorkers(cfg)
	st.Autoscale = !fixed
	st.MinWorkers, st.MaxWorkers = bounds()
	st.ScaleReason, st.DaySeconds = "", 0
	if !fixed {
		st.ScaleReason = m.auto.reason
		if t, ok := m.auto.times[m.auto.count]; ok {
			st.DaySeconds = math.Round(t.seconds*100) / 100
		}
	}
	st.Workers = len(shards)
	st.Shards = st.Shards[:0]
	st.ProcessedDate, st.LagDays = "", 0
	if c.hasProcessed {
		st.ProcessedDate = c.processed.Format(time.DateOnly)
		st.LagDays = int(c.today.Sub(c.processed).Hours() / 24)
	}
	for _, s := range shards {
		st.Epoch = s.epoch
		ss := ShardStatus{Shard: s.shard, Constituencies: len(s.ids), Voters: s.voters, Task: tasks[s.shard]}
		if len(s.ids) > 0 {
			ss.FirstID, ss.LastID = int(s.ids[0]), int(s.ids[len(s.ids)-1])
		}
		st.Shards = append(st.Shards, ss)
	}
	st.Updated = time.Now().UTC()
	return nil
}
