package manager

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"os"
	"regexp"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

// TestRetryFailedDB runs the retries' SQL against a scratch schema, in the database SIM_TEST_DATABASE_URL names, e.g.
// postgres://postgres@localhost:5432/voters. It's skipped without one, as CI has no database.
func TestRetryFailedDB(t *testing.T) {
	url := os.Getenv("SIM_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("SIM_TEST_DATABASE_URL isn't set")
	}
	ctx := context.Background()
	cfg, err := pgxpool.ParseConfig(url)
	if err != nil {
		t.Fatal(err)
	}
	cfg.ConnConfig.RuntimeParams["search_path"] = "sim_retry_test"
	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	clockSQL, err := os.ReadFile("../../../db/sim-clock.sql")
	if err != nil {
		t.Fatal(err)
	}
	simSQL, err := os.ReadFile("../../../db/sim.sql")
	if err != nil {
		t.Fatal(err)
	}
	tasksSQL := regexp.MustCompile(`(?s)CREATE TABLE IF NOT EXISTS sim_tasks \(.*?\n\);`).Find(simSQL)
	if tasksSQL == nil {
		t.Fatal("no sim_tasks table in db/sim.sql")
	}
	exec := func(sql string, args ...any) {
		t.Helper()
		if _, err := pool.Exec(ctx, sql, args...); err != nil {
			t.Fatalf("%s: %v", sql, err)
		}
	}
	exec("DROP SCHEMA IF EXISTS sim_retry_test CASCADE")
	exec("CREATE SCHEMA sim_retry_test")
	defer pool.Exec(context.Background(), "DROP SCHEMA sim_retry_test CASCADE")
	exec(string(clockSQL))
	exec(string(tasksSQL))
	day := time.Date(2026, 12, 26, 0, 0, 0, 0, time.UTC)
	exec("UPDATE sim_clock SET processed_date = $1", day.AddDate(0, 0, -1))
	exec(`INSERT INTO sim_tasks (sim_date, shard, epoch, status, attempts, finished_at, error)
          VALUES ($1, 0, 1, 'FAILED', 1, now(), $2), ($1, 1, 1, 'DONE', 1, now(), NULL)`, day, refused)
	m := New(pool, slog.New(slog.NewTextHandler(io.Discard, nil)), nil, "sim-worker")
	status := func() (s string, attempts int) {
		t.Helper()
		if err := pool.QueryRow(ctx, "SELECT status, attempts FROM sim_tasks WHERE shard = 0 AND sim_date = $1", day).Scan(&s, &attempts); err != nil {
			t.Fatal(err)
		}
		return s, attempts
	}

	// Failed just now: waits for its backoff
	if done, err := m.checkTasks(ctx, day); err != nil || done {
		t.Fatalf("checkTasks: %v %v", done, err)
	}
	if s, _ := status(); s != "FAILED" || m.retrying == "" {
		t.Fatalf("a task that failed just now is %s, retrying %q, want FAILED and waiting", s, m.retrying)
	}
	// After its backoff: retried
	exec("UPDATE sim_tasks SET finished_at = now() - interval '11 seconds' WHERE shard = 0")
	if _, err := m.checkTasks(ctx, day); err != nil {
		t.Fatal(err)
	}
	if s, _ := status(); s != "PENDING" || m.retrying != "" {
		t.Fatalf("a task past its backoff is %s, retrying %q, want PENDING", s, m.retrying)
	}
	// Transient errors don't stop processing, however many attempts
	exec("UPDATE sim_tasks SET status = 'FAILED', attempts = 9, finished_at = now() WHERE shard = 0")
	if _, err := m.checkTasks(ctx, day); err != nil {
		t.Fatalf("a transient failure stopped processing: %v", err)
	}
	// Deterministic errors stop it after MaxAttempts
	exec("UPDATE sim_tasks SET attempts = $1, error = $2 WHERE shard = 0", MaxAttempts, notNull)
	_, err = m.checkTasks(ctx, day)
	var stopped *StoppedError
	if !errors.As(err, &stopped) || stopped.Failed != 1 || stopped.Reason != notNull || stopped.RetryAt.IsZero() {
		t.Fatalf("checkTasks after %d deterministic failures: %v, want a StoppedError", MaxAttempts, err)
	}
	// The manager retries a stop by itself after its cool-down, without POST /internal/retry
	exec("UPDATE sim_tasks SET finished_at = now() - $1::interval WHERE shard = 0", (StopCoolDown + time.Second).String())
	if _, err := m.checkTasks(ctx, day); err != nil {
		t.Fatalf("processing is still stopped after the cool-down: %v", err)
	}
	if s, a := status(); s != "PENDING" || a != MaxAttempts {
		t.Fatalf("a stopped task after its cool-down is %s with %d attempts, want PENDING with %d", s, a, MaxAttempts)
	}
	exec("UPDATE sim_tasks SET status = 'FAILED', finished_at = now() WHERE shard = 0")
	if _, err := m.checkTasks(ctx, day); !errors.As(err, &stopped) {
		t.Fatalf("a task that failed again after its cool-down: %v, want a StoppedError", err)
	}
	// Retrying gives it its attempts again and clears the stop, but leaves processed days alone
	exec(`INSERT INTO sim_tasks (sim_date, shard, epoch, status, attempts, finished_at, error)
          VALUES ($1, 0, 1, 'FAILED', 3, now(), 'old')`, day.AddDate(0, 0, -1))
	if n, err := m.RetryFailed(ctx); err != nil || n != 1 {
		t.Fatalf("RetryFailed: %d %v, want 1", n, err)
	}
	if s, a := status(); s != "PENDING" || a != 0 {
		t.Fatalf("a retried task is %s with %d attempts, want PENDING with 0", s, a)
	}
	if _, err := m.checkTasks(ctx, day); err != nil {
		t.Fatalf("processing is still stopped after the retry: %v", err)
	}
	select {
	case <-m.Reloaded():
	default:
		t.Error("RetryFailed didn't ask for a tick")
	}
}
