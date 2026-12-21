// Package health serves /healthz, /readyz and the process's Prometheus metrics, with prometheus/client_golang, for
// the cluster's collector to scrape from /metrics, see the pods' prometheus.io annotations in deploy/.
package health

import (
	"fmt"
	"net/http"
	"sync"
	"time"

	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/collectors"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

// Server tracks liveness, from the time of the last successful loop, and holds the process's metrics, named
// <prefix>_<name>, with the Go runtime's and the process's.
type Server struct {
	mu       sync.Mutex
	lastTick time.Time
	stale    time.Duration
	// busySince is when the step Busy started, zero when none is running, busyLimit how long it may run
	busySince time.Time
	busyLimit time.Duration
	prefix    string
	registry  *prometheus.Registry
}

// New is a server that reports unhealthy if Tick hasn't been called for the stale duration.
func New(prefix string, stale time.Duration) *Server {
	s := &Server{prefix: prefix, stale: stale, lastTick: time.Now(), registry: prometheus.NewRegistry()}
	s.registry.MustRegister(collectors.NewGoCollector(),
		collectors.NewProcessCollector(collectors.ProcessCollectorOpts{}),
		prometheus.NewGaugeFunc(prometheus.GaugeOpts{Name: prefix + "_last_tick_seconds",
			Help: "When the main loop last completed, in seconds since the epoch"}, func() float64 {
			s.mu.Lock()
			defer s.mu.Unlock()
			return float64(s.lastTick.Unix())
		}))
	return s
}

// Registry is where the server's metrics are registered, e.g. for votersapi.NewCalls.
func (s *Server) Registry() prometheus.Registerer {
	return s.registry
}

// Prefix is the metrics' names' prefix, e.g. sim_worker.
func (s *Server) Prefix() string {
	return s.prefix
}

// Tick records a successful loop.
func (s *Server) Tick() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.lastTick = time.Now()
}

// Busy records that the main loop has started a step that may run for longer than the stale duration, e.g. a sim
// manager's tick that processes several days. The probes report healthy while it runs, for up to limit, and unhealthy
// after that, as the step has hung. Call the function it returns when the step ends, it records a tick.
func (s *Server) Busy(limit time.Duration) (done func()) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.busySince, s.busyLimit = time.Now(), limit
	return func() {
		s.mu.Lock()
		defer s.mu.Unlock()
		s.busySince = time.Time{}
		s.lastTick = time.Now()
	}
}

// Counter registers the counter <prefix>_<name>, with the labels given.
func (s *Server) Counter(name, help string, labels ...string) *prometheus.CounterVec {
	c := prometheus.NewCounterVec(prometheus.CounterOpts{Name: s.prefix + "_" + name, Help: help}, labels)
	s.registry.MustRegister(c)
	return c
}

// Gauge registers the gauge <prefix>_<name>, with the labels given.
func (s *Server) Gauge(name, help string, labels ...string) *prometheus.GaugeVec {
	g := prometheus.NewGaugeVec(prometheus.GaugeOpts{Name: s.prefix + "_" + name, Help: help}, labels)
	s.registry.MustRegister(g)
	return g
}

// Histogram registers the histogram <prefix>_<name>, in seconds, with the default buckets, 5ms to 10s, and the labels
// given.
func (s *Server) Histogram(name, help string, labels ...string) *prometheus.HistogramVec {
	h := prometheus.NewHistogramVec(prometheus.HistogramOpts{Name: s.prefix + "_" + name, Help: help}, labels)
	s.registry.MustRegister(h)
	return h
}

// Bool is a gauge's value for a flag, 1 or 0.
func Bool(b bool) float64 {
	if b {
		return 1
	}
	return 0
}

func (s *Server) healthy() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.busySince.IsZero() {
		return time.Since(s.busySince) < max(s.busyLimit, s.stale)
	}
	return time.Since(s.lastTick) < s.stale
}

// Handler serves /healthz, /readyz and /metrics.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	status := func(w http.ResponseWriter, _ *http.Request) {
		if s.healthy() {
			fmt.Fprintln(w, "ok")
			return
		}
		http.Error(w, "the main loop has stalled", http.StatusServiceUnavailable)
	}
	mux.HandleFunc("/healthz", status)
	mux.HandleFunc("/readyz", status)
	mux.Handle("/metrics", promhttp.HandlerFor(s.registry, promhttp.HandlerOpts{Registry: s.registry}))
	return mux
}
