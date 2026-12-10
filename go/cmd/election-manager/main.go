// The election manager, see docs/spec/elections.md section 8: a backend processor, with no API apart from /healthz,
// /readyz and /metrics, that moves elections through their statuses, records sitting members' deaths as vacancies and
// calls their by-elections. It runs as a one-replica StatefulSet and holds a Postgres advisory lock, so a second pod
// during a rollout waits. It ticks every 2 real seconds, reading the virtual clock.
package main

import (
	"context"
	"errors"
	"flag"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/elections"
	"github.com/pc-dae-voters/voters/go/internal/health"
	"github.com/pc-dae-voters/voters/go/internal/lock"
	"github.com/pc-dae-voters/voters/go/internal/vacancies"
)

var version = "dev"

func main() {
	listen := flag.String("listen", ":8080", "address for /healthz, /readyz and /metrics")
	interval := flag.Duration("interval", 2*time.Second, "time between ticks")
	flag.Parse()
	log := slog.New(slog.NewJSONHandler(os.Stdout, nil))
	if err := run(*listen, *interval, log); err != nil {
		log.Error("election manager stopped", "error", err)
		os.Exit(1)
	}
}

func run(listen string, interval time.Duration, log *slog.Logger) error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	status := health.New("election_manager", time.Minute)
	server := &http.Server{Addr: listen, Handler: status.Handler(), ReadHeaderTimeout: 5 * time.Second}
	go func() {
		if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Error("health server", "error", err)
		}
	}()
	defer server.Shutdown(context.Background())

	pool, err := db.Open(ctx, 4, 10*time.Minute)
	if err != nil {
		return err
	}
	defer pool.Close()
	log.Info("election manager started", "version", version)

	electionManager := &elections.Manager{Pool: pool, Log: log,
		Changed: func(to string) { status.Add("status_changes_total", 1) }}
	vacancyManager := &vacancies.Manager{Pool: pool, Log: log}
	var held *lock.Lock
	defer func() {
		if held != nil {
			held.Release(context.Background())
		}
	}()

	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		if held == nil {
			held, err = lock.TryAcquire(ctx, pool, "voters-election-manager")
			if err != nil {
				log.Warn("advisory lock", "error", err)
			} else if held != nil {
				log.Info("this replica is the election manager")
			}
		} else if err := held.Check(ctx); err != nil {
			log.Warn("lost the advisory lock's connection", "error", err)
			held = nil
		}
		status.Set("leader", map[bool]float64{true: 1, false: 0}[held != nil])
		if held == nil {
			// Waiting for the other replica, still healthy
			status.Tick()
		} else if err := tick(ctx, electionManager, vacancyManager, status); err != nil {
			log.Error("tick", "error", err)
			status.Add("errors_total", 1)
		} else {
			status.Tick()
		}
		select {
		case <-ctx.Done():
			log.Info("election manager stopping")
			return nil
		case <-ticker.C:
		}
	}
}

func tick(ctx context.Context, e *elections.Manager, v *vacancies.Manager, status *health.Server) error {
	deaths, byElections, err := v.Tick(ctx)
	if err != nil {
		return err
	}
	status.Add("vacancies_total", float64(deaths))
	status.Add("by_elections_total", float64(byElections))
	_, err = e.Tick(ctx)
	return err
}
