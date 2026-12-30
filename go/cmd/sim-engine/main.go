// The simulation engine, see docs/spec/elections.md section 10, one binary in two modes:
//
//	--mode=manager  one replica, holding an advisory lock: assigns the workers' ranges and scales the sim-worker
//	                StatefulSet, runs the simulated days and the polling-day cap, and serves the internal API for sim-api
//	--mode=worker   a pod of the sim-worker StatefulSet: runs its range's daily tasks and casts simulated votes
//
// Both serve /healthz, /readyz and /metrics.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/forecast"
	"github.com/pc-dae-voters/voters/go/internal/health"
	"github.com/pc-dae-voters/voters/go/internal/k8s"
	"github.com/pc-dae-voters/voters/go/internal/lock"
	"github.com/pc-dae-voters/voters/go/internal/manager"
	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/pc-dae-voters/voters/go/internal/worker"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

var version = "dev"

func main() {
	mode := flag.String("mode", "", "manager or worker")
	listen := flag.String("listen", ":8080", "address for the internal API, /healthz, /readyz and /metrics")
	interval := flag.Duration("interval", time.Second, "time between ticks")
	workerSet := flag.String("worker-statefulset", "sim-worker", "the worker StatefulSet the manager scales")
	shardFlag := flag.Int("shard", -1, "the worker's shard, by default the ordinal in the pod's name")
	minWorkers := flag.Int("min-workers", envInt("SIM_MIN_WORKERS", manager.MinWorkers),
		"the fewest workers the manager chooses, unless a count is set through sim-api, default SIM_MIN_WORKERS or 1")
	maxWorkers := flag.Int("max-workers", envInt("SIM_MAX_WORKERS", manager.MaxWorkers),
		"the most workers the manager chooses, unless a count is set through sim-api, default SIM_MAX_WORKERS or 4")
	votersAPI := flag.String("voters-api", os.Getenv("VOTERS_API_URL"),
		"the voters API the workers vote and record the population's events through, e.g. http://voters-api:8080, default VOTERS_API_URL, none votes in the database")
	flag.Parse()
	manager.MinWorkers, manager.MaxWorkers = *minWorkers, *maxWorkers
	log := slog.New(requestid.LogHandler(slog.NewJSONHandler(os.Stdout, nil))).With("mode", *mode)
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()
	shutdownTracing, err := tracing.Start(ctx, "sim-"+*mode, version, log)
	if err != nil {
		log.Error("sim-engine stopped", "error", err)
		os.Exit(1)
	}
	defer shutdownTracing(context.Background())
	switch *mode {
	case "manager":
		err = runManager(ctx, *listen, *interval, *workerSet, log)
	case "worker":
		err = runWorker(ctx, *listen, *interval, *shardFlag, *votersAPI, log)
	default:
		err = fmt.Errorf("--mode must be manager or worker")
	}
	if err != nil {
		log.Error("sim-engine stopped", "error", err)
		os.Exit(1)
	}
}

func serve(listen string, mux *http.ServeMux, log *slog.Logger) func() {
	// The internal API's requests continue sim-api's traces, the probes and metrics aren't traced, and have sim-api's
	// correlation id
	server := &http.Server{Addr: listen, Handler: tracing.Handler(requestid.Handler(mux)), ReadHeaderTimeout: 5 * time.Second}
	go func() {
		if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			log.Error("http server", "error", err)
		}
	}()
	return func() { _ = server.Shutdown(context.Background()) }
}

func runManager(ctx context.Context, listen string, interval time.Duration, workerSet string, log *slog.Logger) error {
	status := health.New("sim_manager", time.Minute)
	errorsTotal := status.Counter("errors_total", "Ticks that failed, other than with processing stopped").WithLabelValues()
	processingStopped := status.Gauge("processing_stopped",
		"1 while processing is stopped on a day's tasks that failed with errors that aren't transient, otherwise 0").WithLabelValues()
	leader := status.Gauge("leader", "1 if this replica holds the lock and runs the simulation, otherwise 0").WithLabelValues()
	lagDays := status.Gauge("lag_days", "Simulated days the workers' daily tasks are behind the virtual clock").WithLabelValues()
	workers := status.Gauge("workers", "The workers the manager has chosen").WithLabelValues()
	tickSeconds := status.Histogram("tick_seconds", "How long a tick took").WithLabelValues()
	pool, err := db.Open(ctx, 4, 10*time.Minute)
	if err != nil {
		return err
	}
	defer pool.Close()

	var scaler manager.Scaler
	if client, err := k8s.InCluster(); err != nil {
		log.Warn("not scaling the workers", "reason", err)
	} else {
		scaler = client
	}
	m := manager.New(pool, log, scaler, workerSet)
	m.Project = func(ctx context.Context, electionID int, settings json.RawMessage) (any, error) {
		return forecast.Project(ctx, pool, electionID, settings)
	}
	mux := http.NewServeMux()
	m.Handle(mux)
	mux.Handle("/", status.Handler())
	defer serve(listen, mux, log)()
	log.Info("sim manager started", "version", version)

	var held *lock.Lock
	defer func() {
		if held != nil {
			held.Release(context.Background())
		}
	}()
	stops := &stopLog{log: log}
	ticker := time.NewTicker(interval)
	defer ticker.Stop()
	for {
		if held == nil {
			held, err = lock.TryAcquire(ctx, pool, "voters-sim-manager")
			if err != nil {
				log.Warn("advisory lock", "error", err)
			} else if held != nil {
				log.Info("this replica is the sim manager")
			}
		} else if err := held.Check(ctx); err != nil {
			log.Warn("lost the advisory lock's connection", "error", err)
			held = nil
		}
		m.SetLeader(held != nil)
		leader.Set(health.Bool(held != nil))
		start := time.Now()
		if held == nil {
			status.Tick()
		} else {
			err := managerTick(requestid.Start(ctx), m, status)
			tickSeconds.Observe(time.Since(start).Seconds())
			stopped := stops.observe(err)
			processingStopped.Set(health.Bool(stopped))
			switch {
			case stopped:
				// Processing stopped on failed tasks is a state, logged when it changes and shown in the status and
				// the gauge, the manager itself is healthy
			case err != nil:
				log.ErrorContext(ctx, "tick", "error", err)
				errorsTotal.Inc()
			}
			if err == nil || stopped {
				st := m.Status()
				lagDays.Set(float64(st.LagDays))
				workers.Set(float64(st.Workers))
			}
			status.Tick()
		}
		select {
		case <-ctx.Done():
			log.Info("sim manager stopping")
			return nil
		case <-ticker.C:
		case <-m.Reloaded():
		}
	}
}

// managerTickLimit is how long a manager's tick may run before the probes report it hung. A tick processes up to
// manager.DaysPerTick days, and one day can add thousands of users, so it can run for minutes.
const managerTickLimit = 20 * time.Minute

// managerTick runs the manager's tick, the probes report healthy while it runs, up to managerTickLimit. A tick is a
// trace of its own, with the database queries and the calls to the Kubernetes API as its spans, and has its own
// correlation id, see requestid.Start.
func managerTick(ctx context.Context, m *manager.Manager, status *health.Server) error {
	done := status.Busy(managerTickLimit)
	defer done()
	ctx, span := tracing.Tracer().Start(ctx, "sim-manager tick", trace.WithAttributes(requestid.Attributes(ctx)...))
	defer span.End()
	err := m.Tick(ctx)
	if err != nil {
		span.RecordError(err)
		span.SetStatus(codes.Error, err.Error())
	}
	return err
}

func runWorker(ctx context.Context, listen string, interval time.Duration, shardFlag int, votersAPI string, log *slog.Logger) error {
	shard := shardFlag
	if shard < 0 {
		hostname, _ := os.Hostname()
		n, err := worker.Ordinal(hostname)
		if err != nil {
			return fmt.Errorf("give --shard or run in the StatefulSet: %w", err)
		}
		shard = n
	}
	log = log.With("shard", shard)
	status := health.New("sim_worker", 5*time.Minute)
	errorsTotal := status.Counter("errors_total", "Ticks that failed").WithLabelValues()
	tasks := status.Counter("tasks_total", "Daily tasks completed").WithLabelValues()
	events := status.Counter("events_total", "The population's events in completed daily tasks, by event, e.g. births",
		"event")
	votes := status.Counter("votes_total", "Simulated ballots cast").WithLabelValues()
	assigned := status.Gauge("assigned", "1 if the worker has a range of constituencies, otherwise 0").WithLabelValues()
	taskSeconds := status.Histogram("task_seconds", "How long a tick with a daily task or voting took").WithLabelValues()
	calls := votersapi.NewCalls(status.Registry(), status.Prefix())
	apiVotes := status.Counter("api_votes_total", "Ballots through the voters API, by outcome: cast, skipped or failed",
		"outcome")
	pool, err := db.Open(ctx, 4, 10*time.Minute)
	if err != nil {
		return err
	}
	defer pool.Close()
	mux := http.NewServeMux()
	mux.Handle("/", status.Handler())
	defer serve(listen, mux, log)()
	log.Info("sim worker started", "version", version, "votersAPI", votersAPI)

	var api *votersapi.Client
	if votersAPI != "" {
		api = votersapi.New(votersAPI, 64)
	}
	w := &worker.Worker{Pool: pool, Log: log, Shard: shard, Steps: steps(pool, log, api, calls),
		Vote: voter(pool, log, api, calls, apiVotes)}
	// Idle workers look for the next day's task four times a tick, so catching up isn't held back
	ticker := time.NewTicker(max(interval/4, 50*time.Millisecond))
	defer ticker.Stop()
	for {
		start := time.Now()
		// A tick, with its daily task or ballots and their calls to voters-api, has its own correlation id
		res, err := w.Tick(requestid.Start(ctx))
		if res.Task != nil || res.Votes > 0 {
			taskSeconds.Observe(time.Since(start).Seconds())
		}
		var taskErr *worker.TaskError
		if err != nil {
			// A failed task is logged by the worker, with its date, shard and attempt
			if !errors.As(err, &taskErr) {
				log.Error("tick", "error", err)
			}
			errorsTotal.Inc()
		}
		if res.Task != nil && err == nil {
			tasks.Inc()
			for k, v := range res.Counts {
				events.WithLabelValues(k).Add(float64(v))
			}
		}
		votes.Add(float64(res.Votes))
		assigned.Set(health.Bool(res.Assigned))
		status.Tick()
		// Straight on to the next task while catching up
		if res.Task != nil && err == nil {
			select {
			case <-ctx.Done():
				return nil
			default:
				continue
			}
		}
		select {
		case <-ctx.Done():
			log.Info("sim worker stopping")
			return nil
		case <-ticker.C:
		}
	}
}

// envInt is the environment variable's integer value, or def if it isn't set or isn't a number.
func envInt(name string, def int) int {
	if n, err := strconv.Atoi(os.Getenv(name)); err == nil {
		return n
	}
	return def
}
