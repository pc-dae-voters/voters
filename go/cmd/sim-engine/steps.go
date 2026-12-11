package main

import (
	"log/slog"
	"os"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/nominations"
	"github.com/pc-dae-voters/voters/go/internal/population"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/pc-dae-voters/voters/go/internal/voting"
	"github.com/pc-dae-voters/voters/go/internal/worker"
)

// steps are a daily task's steps, in order. The population's events go through the voters API as the simulator's
// user, VOTERS_SIMULATOR_USERNAME, default simulator, if the API's address and VOTERS_SIMULATOR_PASSWORD are given.
func steps(pool *pgxpool.Pool, log *slog.Logger, api *votersapi.Client, metric func(string, float64)) []worker.Step {
	var through *population.API
	if secret := os.Getenv("VOTERS_SIMULATOR_PASSWORD"); api != nil && secret != "" {
		username := os.Getenv("VOTERS_SIMULATOR_USERNAME")
		if username == "" {
			username = "simulator"
		}
		through = &population.API{Session: votersapi.NewSession(api, username, secret, metric), Pool: pool, Log: log}
	}
	return []worker.Step{population.Step(through), nominations.Step()}
}

// voter casts the simulated votes on polling day, through the voters API if it's given, adding to the worker's
// metrics.
func voter(pool *pgxpool.Pool, log *slog.Logger, api *votersapi.Client, metric func(string, float64)) worker.Voter {
	v := voting.New(pool, log)
	v.Metric = metric
	v.API = api
	return v.Vote
}
