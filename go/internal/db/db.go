// Package db opens the voters database's connection pool, configured by the standard PGHOST, PGPORT, PGDATABASE,
// PGUSER and PGPASSWORD environment variables, as the Python loaders and voters-api are.
package db

import (
	"context"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
)

// Open connects to the database, waiting for it for up to the timeout. Its queries are traced, see tracing.QueryTracer.
func Open(ctx context.Context, maxConns int32, timeout time.Duration) (*pgxpool.Pool, error) {
	config, err := pgxpool.ParseConfig("")
	if err != nil {
		return nil, fmt.Errorf("database configuration: %w", err)
	}
	config.MaxConns = maxConns
	// Queries are spans inside a traced span, e.g. a tick's, see tracing.QueryTracer
	config.ConnConfig.Tracer = tracing.QueryTracer{}
	deadline := time.Now().Add(timeout)
	for {
		pool, err := pgxpool.NewWithConfig(ctx, config)
		if err == nil {
			if err = pool.Ping(ctx); err == nil {
				return pool, nil
			}
			pool.Close()
		}
		if time.Now().After(deadline) {
			return nil, fmt.Errorf("connect to the database: %w", err)
		}
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-time.After(5 * time.Second):
		}
	}
}

// Querier is a pool, connection or transaction.
type Querier interface {
	Query(ctx context.Context, sql string, args ...any) (pgx.Rows, error)
	QueryRow(ctx context.Context, sql string, args ...any) pgx.Row
}

// Run runs a statement that returns no rows, e.g. an UPDATE, returning the number of rows it changed.
func Run(ctx context.Context, q Querier, sql string, args ...any) (int64, error) {
	rows, err := q.Query(ctx, sql, args...)
	if err != nil {
		return 0, err
	}
	rows.Close()
	return rows.CommandTag().RowsAffected(), rows.Err()
}
