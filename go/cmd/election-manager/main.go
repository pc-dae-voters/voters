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

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/elections"
	"github.com/pc-dae-voters/voters/go/internal/health"
	"github.com/pc-dae-voters/voters/go/internal/lock"
	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/vacancies"
	"github.com/prometheus/client_golang/prometheus"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

var version = "dev"

func main() {
	listen := flag.String("listen", ":8080", "address for /healthz, /readyz and /metrics")
	interval := flag.Duration("interval", 2*time.Second, "time between ticks")
	flag.Parse()
	log := slog.New(requestid.LogHandler(slog.NewJSONHandler(os.Stdout, nil)))
	if err := run(*listen, *interval, log); err != nil {
		log.Error("election manager stopped", "error", err)
		os.Exit(1)
	}
}

func run(listen string, interval time.Duration, log *slog.Logger) error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	shutdownTracing, err := tracing.Start(ctx, "election-manager", version, log)
	if err != nil {
		return err
	}
	defer shutdownTracing(context.Background())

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

	m := newMetrics(status)
	electionManager := &elections.Manager{Pool: pool, Log: log,
		Changed: func(to string) { m.statusChanges.WithLabelValues(to).Inc() }}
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
		m.leader.Set(health.Bool(held != nil))
		if held == nil {
			// Waiting for the other replica, still healthy, the leader reports the elections
			m.elections.Reset()
			status.Tick()
		} else if err := tick(requestid.Start(ctx), pool, electionManager, vacancyManager, m); err != nil {
			log.Error("tick", "error", err)
			m.errors.Inc()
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

// metrics are the election manager's, election_manager_<name>.
type metrics struct {
	statusChanges     *prometheus.CounterVec
	errors, vacancies prometheus.Counter
	byElections       prometheus.Counter
	leader            prometheus.Gauge
	elections         *prometheus.GaugeVec
	tickSeconds       prometheus.Observer
}

func newMetrics(s *health.Server) *metrics {
	return &metrics{
		statusChanges: s.Counter("status_changes_total", "Elections moved to a new status, by the new status", "status"),
		errors:        s.Counter("errors_total", "Ticks that failed").WithLabelValues(),
		vacancies:     s.Counter("vacancies_total", "Sitting members' deaths recorded as vacancies").WithLabelValues(),
		byElections:   s.Counter("by_elections_total", "By-elections called").WithLabelValues(),
		leader:        s.Gauge("leader", "1 if this replica holds the lock and runs the elections, otherwise 0").WithLabelValues(),
		elections:     s.Gauge("elections", "Elections, by status", "status"),
		tickSeconds:   s.Histogram("tick_seconds", "How long a tick took").WithLabelValues(),
	}
}

// tick is the leader's tick, a trace of its own, with the database queries as its spans, and its own correlation id,
// see requestid.Start.
func tick(ctx context.Context, pool *pgxpool.Pool, e *elections.Manager, v *vacancies.Manager, m *metrics) (err error) {
	start := time.Now()
	ctx, span := tracing.Tracer().Start(ctx, "election-manager tick", trace.WithAttributes(requestid.Attributes(ctx)...))
	defer func() {
		m.tickSeconds.Observe(time.Since(start).Seconds())
		if err != nil {
			span.RecordError(err)
			span.SetStatus(codes.Error, err.Error())
		}
		span.End()
	}()
	deaths, byElections, err := v.Tick(ctx)
	if err != nil {
		return err
	}
	m.vacancies.Add(float64(deaths))
	m.byElections.Add(float64(byElections))
	if _, err = e.Tick(ctx); err != nil {
		return err
	}
	return countElections(ctx, pool, m.elections)
}

// countElections sets the gauge to the number of elections in each status, dropping the statuses no election has.
func countElections(ctx context.Context, pool *pgxpool.Pool, gauge *prometheus.GaugeVec) error {
	rows, err := pool.Query(ctx, `SELECT status, count(*) FROM elections GROUP BY status`)
	if err != nil {
		return err
	}
	defer rows.Close()
	counts := map[string]int64{}
	for rows.Next() {
		var status string
		var n int64
		if err := rows.Scan(&status, &n); err != nil {
			return err
		}
		counts[status] = n
	}
	if err := rows.Err(); err != nil {
		return err
	}
	gauge.Reset()
	for status, n := range counts {
		gauge.WithLabelValues(status).Set(float64(n))
	}
	return nil
}
