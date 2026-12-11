package main

import (
	"log/slog"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/nominations"
	"github.com/pc-dae-voters/voters/go/internal/population"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/pc-dae-voters/voters/go/internal/voting"
	"github.com/pc-dae-voters/voters/go/internal/worker"
)

// steps are a daily task's steps, in order.
func steps(log *slog.Logger) []worker.Step {
	return []worker.Step{population.Step(), nominations.Step()}
}

// voter casts the simulated votes on polling day, through the voters API at apiURL if it's given, adding to the
// worker's metrics.
func voter(pool *pgxpool.Pool, log *slog.Logger, apiURL string, metric func(string, float64)) worker.Voter {
	v := voting.New(pool, log)
	v.Metric = metric
	if apiURL != "" {
		v.API = votersapi.New(apiURL, 64)
	}
	return v.Vote
}
