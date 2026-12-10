package main

import (
	"log/slog"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/worker"
)

// steps are a daily task's steps, in order.
func steps(log *slog.Logger) []worker.Step {
	return nil
}

// voter casts the simulated votes on polling day.
func voter(pool *pgxpool.Pool, log *slog.Logger) worker.Voter {
	return nil
}
