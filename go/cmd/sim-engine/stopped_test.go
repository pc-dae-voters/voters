package main

import (
	"bytes"
	"errors"
	"log/slog"
	"strings"
	"testing"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/manager"
)

func TestStopLog(t *testing.T) {
	var buf bytes.Buffer
	s := &stopLog{log: slog.New(slog.NewJSONHandler(&buf, nil))}
	day := time.Date(2026, 12, 26, 0, 0, 0, 0, time.UTC)
	stop := &manager.StoppedError{Date: day, Failed: 1, Reason: "population: deaths: ERROR: bad", RetryAt: day.Add(time.Hour)}
	for i := 0; i < 100; i++ {
		if !s.observe(stop) {
			t.Fatal("a StoppedError isn't stopped")
		}
	}
	if s.observe(errors.New("read the settings: connection refused")) {
		t.Error("another error is stopped")
	}
	lines := strings.Split(strings.TrimSpace(buf.String()), "\n")
	if len(lines) != 1 || !strings.Contains(lines[0], `"level":"WARN"`) || !strings.Contains(lines[0], `"date":"2026-12-26"`) {
		t.Fatalf("100 ticks stopped logged %d lines, want one WARN: %s", len(lines), buf.String())
	}
	buf.Reset()
	s.observe(&manager.StoppedError{Date: day.AddDate(0, 0, 1), Failed: 2, Reason: "nominations: ERROR: other"})
	if n := strings.Count(buf.String(), "processing stopped"); n != 1 {
		t.Errorf("a new reason logged %d lines, want 1", n)
	}
	buf.Reset()
	s.observe(nil)
	s.observe(nil)
	if n := strings.Count(buf.String(), "processing resumed"); n != 1 || !strings.Contains(buf.String(), `"level":"INFO"`) {
		t.Errorf("clearing the stop logged %q, want one INFO line", buf.String())
	}
}
