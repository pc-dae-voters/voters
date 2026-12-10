// Package clock reads the virtual clock, db/sim-clock.sql. The virtual time is Europe/London local time,
// sim_now = anchor_sim + (now - anchor_real) x effective_rate, frozen while paused.
package clock

import (
	"context"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/db"
)

// Now is the virtual date and time, a local time in Europe/London, returned with a UTC location.
func Now(ctx context.Context, q db.Querier) (time.Time, error) {
	var now time.Time
	err := q.QueryRow(ctx, "SELECT sim_now()").Scan(&now)
	return now, err
}

// Today is the virtual date, at midnight UTC.
func Today(ctx context.Context, q db.Querier) (time.Time, error) {
	var today time.Time
	err := q.QueryRow(ctx, "SELECT sim_today()").Scan(&today)
	return today, err
}

// Date is the date part of a time, at midnight UTC.
func Date(t time.Time) time.Time {
	return time.Date(t.Year(), t.Month(), t.Day(), 0, 0, 0, 0, time.UTC)
}
