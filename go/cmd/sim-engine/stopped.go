package main

import (
	"errors"
	"log/slog"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/manager"
)

// stopLog logs processing stopped on failed tasks once when it starts, again when its reason changes, and when it
// clears, rather than on every tick, so a stop that lasts doesn't fill the log. The status and the processing_stopped
// gauge show it for as long as it lasts.
type stopLog struct {
	log     *slog.Logger
	current string
}

// observe takes a tick's error and returns whether processing is stopped. Errors other than a StoppedError are left
// to the caller.
func (s *stopLog) observe(err error) bool {
	var stopped *manager.StoppedError
	if !errors.As(err, &stopped) {
		if err == nil && s.current != "" {
			s.log.Info("processing resumed", "was", s.current)
			s.current = ""
		}
		return false
	}
	if msg := stopped.Error(); msg != s.current {
		s.log.Warn("processing stopped", "date", stopped.Date.Format(time.DateOnly), "failedTasks", stopped.Failed,
			"attempts", manager.MaxAttempts, "error", stopped.Reason, "retryAt", stopped.RetryAt.UTC().Format(time.RFC3339),
			"action", "retried automatically every "+manager.StopCoolDown.String()+", or now from the simulator's Workers page")
		s.current = msg
	}
	return true
}
