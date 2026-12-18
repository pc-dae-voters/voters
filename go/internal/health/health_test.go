package health

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func get(t *testing.T, h http.Handler, path string) (int, string) {
	t.Helper()
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, path, nil))
	body, _ := io.ReadAll(rec.Body)
	return rec.Code, string(body)
}

// TestMetrics checks /metrics serves the registered metrics, with their labels, the last tick and the Go runtime's.
func TestMetrics(t *testing.T) {
	s := New("test", time.Minute)
	s.Counter("events_total", "Events", "event").WithLabelValues("births").Add(3)
	s.Gauge("leader", "Leader").WithLabelValues().Set(Bool(true))
	s.Histogram("tick_seconds", "Tick").WithLabelValues().Observe(0.01)
	code, body := get(t, s.Handler(), "/metrics")
	if code != http.StatusOK {
		t.Fatalf("status %d", code)
	}
	for _, want := range []string{
		"# TYPE test_events_total counter", `test_events_total{event="births"} 3`,
		"# TYPE test_leader gauge", "test_leader 1",
		"# TYPE test_tick_seconds histogram", `test_tick_seconds_bucket{le="0.01"} 1`, "test_tick_seconds_count 1",
		"# TYPE test_last_tick_seconds gauge", "go_goroutines ",
	} {
		if !strings.Contains(body, want) {
			t.Errorf("/metrics has no %q", want)
		}
	}
}

// TestHealth checks the probes fail once the main loop has stalled.
func TestHealth(t *testing.T) {
	s := New("test", 50*time.Millisecond)
	for _, path := range []string{"/healthz", "/readyz"} {
		if code, _ := get(t, s.Handler(), path); code != http.StatusOK {
			t.Errorf("%s: status %d, want 200", path, code)
		}
	}
	time.Sleep(60 * time.Millisecond)
	if code, _ := get(t, s.Handler(), "/healthz"); code != http.StatusServiceUnavailable {
		t.Errorf("stalled: status %d, want 503", code)
	}
	s.Tick()
	if code, _ := get(t, s.Handler(), "/healthz"); code != http.StatusOK {
		t.Errorf("after a tick: status %d, want 200", code)
	}
}

// TestBusy checks the probes stay healthy while a step longer than the stale duration runs, fail once it has run for
// longer than its limit, as it has hung, and fail again once the loop stops ticking after the step.
func TestBusy(t *testing.T) {
	s := New("test", 50*time.Millisecond)
	done := s.Busy(200 * time.Millisecond)
	time.Sleep(100 * time.Millisecond)
	if code, _ := get(t, s.Handler(), "/healthz"); code != http.StatusOK {
		t.Errorf("busy past the stale duration: status %d, want 200", code)
	}
	done()
	if code, _ := get(t, s.Handler(), "/readyz"); code != http.StatusOK {
		t.Errorf("after the step: status %d, want 200", code)
	}
	time.Sleep(60 * time.Millisecond)
	if code, _ := get(t, s.Handler(), "/healthz"); code != http.StatusServiceUnavailable {
		t.Errorf("stopped ticking after the step: status %d, want 503", code)
	}

	s.Busy(100 * time.Millisecond)
	time.Sleep(60 * time.Millisecond)
	if code, _ := get(t, s.Handler(), "/healthz"); code != http.StatusOK {
		t.Errorf("busy: status %d, want 200", code)
	}
	time.Sleep(60 * time.Millisecond)
	if code, _ := get(t, s.Handler(), "/healthz"); code != http.StatusServiceUnavailable {
		t.Errorf("busy past its limit: status %d, want 503", code)
	}
}
