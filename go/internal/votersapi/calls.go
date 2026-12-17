package votersapi

import (
	"time"

	"github.com/prometheus/client_golang/prometheus"
)

// Calls are the metrics of a process's calls to the voters API, labelled with the call's name, e.g. login or vote:
// <prefix>_api_requests_total, <prefix>_api_request_errors_total and the histogram <prefix>_api_request_seconds.
// A nil Calls records nothing.
type Calls struct {
	Requests *prometheus.CounterVec
	Errors   *prometheus.CounterVec
	Seconds  *prometheus.HistogramVec
}

// NewCalls registers the calls' metrics.
func NewCalls(registry prometheus.Registerer, prefix string) *Calls {
	c := &Calls{
		Requests: prometheus.NewCounterVec(prometheus.CounterOpts{Name: prefix + "_api_requests_total",
			Help: "Calls to the voters API"}, []string{"call"}),
		Errors: prometheus.NewCounterVec(prometheus.CounterOpts{Name: prefix + "_api_request_errors_total",
			Help: "Calls to the voters API that failed, or that it refused"}, []string{"call"}),
		Seconds: prometheus.NewHistogramVec(prometheus.HistogramOpts{Name: prefix + "_api_request_seconds",
			Help: "How long calls to the voters API took"}, []string{"call"}),
	}
	registry.MustRegister(c.Requests, c.Errors, c.Seconds)
	return c
}

// Timed runs the call, recording it.
func (c *Calls) Timed(call string, f func() error) error {
	start := time.Now()
	err := f()
	if c != nil {
		c.Requests.WithLabelValues(call).Inc()
		c.Seconds.WithLabelValues(call).Observe(time.Since(start).Seconds())
		if err != nil {
			c.Errors.WithLabelValues(call).Inc()
		}
	}
	return err
}
