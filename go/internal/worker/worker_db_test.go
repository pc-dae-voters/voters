package worker

import (
	"bytes"
	"context"
	"errors"
	"log/slog"
	"os"
	"regexp"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/codes"
	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/sdk/trace/tracetest"
)

// TestFailedTaskLogged runs a failing task against a scratch schema, in the database SIM_TEST_DATABASE_URL names, and
// checks the failure is recorded and logged with its date, shard and attempt. It's skipped without one, as CI has no
// database.
func TestFailedTaskLogged(t *testing.T) {
	url := os.Getenv("SIM_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("SIM_TEST_DATABASE_URL isn't set")
	}
	ctx := context.Background()
	cfg, err := pgxpool.ParseConfig(url)
	if err != nil {
		t.Fatal(err)
	}
	cfg.ConnConfig.RuntimeParams["search_path"] = "sim_worker_test"
	pool, err := pgxpool.NewWithConfig(ctx, cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	simSQL, err := os.ReadFile("../../../db/sim.sql")
	if err != nil {
		t.Fatal(err)
	}
	tasksSQL := regexp.MustCompile(`(?s)CREATE TABLE IF NOT EXISTS sim_tasks \(.*?\n\);`).Find(simSQL)
	for _, sql := range []string{"DROP SCHEMA IF EXISTS sim_worker_test CASCADE", "CREATE SCHEMA sim_worker_test", string(tasksSQL),
		"INSERT INTO sim_tasks (sim_date, shard, epoch, attempts) VALUES ('2026-12-26', 2, 1, 1)"} {
		if _, err := pool.Exec(ctx, sql); err != nil {
			t.Fatalf("%s: %v", sql, err)
		}
	}
	defer pool.Exec(context.Background(), "DROP SCHEMA sim_worker_test CASCADE")
	recorder := tracetest.NewSpanRecorder()
	previous := otel.GetTracerProvider()
	otel.SetTracerProvider(sdktrace.NewTracerProvider(sdktrace.WithSpanProcessor(recorder)))
	defer otel.SetTracerProvider(previous)
	var buf bytes.Buffer
	refused := errors.New(`Post "http://voters-api:8080/api/auth/login": dial tcp 10.96.132.153:8080: connect: connection refused`)
	w := &Worker{Pool: pool, Log: slog.New(slog.NewJSONHandler(&buf, nil)).With("shard", 2), Shard: 2,
		Steps: []Step{{Name: "population", Run: func(context.Context, pgx.Tx, *Task, Counts) error { return refused }}}}
	task, err := w.claim(ctx, 1)
	if err != nil || task == nil {
		t.Fatalf("claim: %v %v", task, err)
	}
	_, err = w.run(ctx, task)
	var taskErr *TaskError
	if !errors.As(err, &taskErr) {
		t.Fatalf("run: %v, want a TaskError", err)
	}
	var status, errText string
	var finished *time.Time
	if err := pool.QueryRow(ctx, "SELECT status, error, finished_at FROM sim_tasks").Scan(&status, &errText, &finished); err != nil {
		t.Fatal(err)
	}
	if status != "FAILED" || !strings.Contains(errText, "connection refused") || finished == nil {
		t.Errorf("the task is %s, %q, finished %v, want FAILED with the error", status, errText, finished)
	}
	log := buf.String()
	for _, want := range []string{`"level":"WARN"`, `"msg":"task failed"`, `"date":"2026-12-26"`, `"shard":2`, `"attempt":2`,
		`"transient":true`, `connection refused`} {
		if !strings.Contains(log, want) {
			t.Errorf("the log has no %s: %s", want, log)
		}
	}
	// The task's trace: its span, failed, with the step's
	spans := map[string]sdktrace.ReadOnlySpan{}
	for _, s := range recorder.Ended() {
		spans[s.Name()] = s
	}
	taskSpan, step := spans["daily task"], spans["step population"]
	if taskSpan == nil || step == nil {
		t.Fatalf("spans %v, want the daily task's and its step's", spans)
	}
	if taskSpan.Status().Code != codes.Error || step.Parent().SpanID() != taskSpan.SpanContext().SpanID() {
		t.Errorf("task span status %v, step's parent %s", taskSpan.Status(), step.Parent().SpanID())
	}
}
