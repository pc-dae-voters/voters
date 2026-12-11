// Package health serves /healthz, /readyz and a few Prometheus metrics in the text format, without dependencies.
package health

import (
	"fmt"
	"net/http"
	"sort"
	"sync"
	"time"
)

// Server tracks liveness, from the time of the last successful loop, and named counters and gauges.
type Server struct {
	mu       sync.Mutex
	lastTick time.Time
	stale    time.Duration
	counters map[string]float64
	gauges   map[string]float64
	prefix   string
}

// New is a server that reports unhealthy if Tick hasn't been called for the stale duration.
func New(prefix string, stale time.Duration) *Server {
	return &Server{prefix: prefix, stale: stale, lastTick: time.Now(), counters: map[string]float64{},
		gauges: map[string]float64{}}
}

// Tick records a successful loop.
func (s *Server) Tick() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.lastTick = time.Now()
}

// Add increments a counter.
func (s *Server) Add(name string, value float64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.counters[name] += value
}

// Set sets a gauge.
func (s *Server) Set(name string, value float64) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.gauges[name] = value
}

func (s *Server) healthy() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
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
	mux.HandleFunc("/metrics", func(w http.ResponseWriter, _ *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		write := func(kind string, values map[string]float64) {
			names := make([]string, 0, len(values))
			for name := range values {
				names = append(names, name)
			}
			sort.Strings(names)
			for _, name := range names {
				fmt.Fprintf(w, "# TYPE %s_%s %s\n%s_%s %g\n", s.prefix, name, kind, s.prefix, name, values[name])
			}
		}
		write("counter", s.counters)
		write("gauge", s.gauges)
		fmt.Fprintf(w, "# TYPE %s_last_tick_seconds gauge\n%s_last_tick_seconds %d\n", s.prefix, s.prefix, s.lastTick.Unix())
	})
	return mux
}
