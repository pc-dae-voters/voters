// Package lock holds a Postgres session advisory lock, so only one replica of a singleton, e.g. the election manager,
// does its work, a second pod during a rollout waits.
package lock

import (
	"context"
	"fmt"
	"hash/fnv"

	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/db"
)

// Lock is a held advisory lock, on its own connection, released when the connection is.
type Lock struct {
	conn *pgxpool.Conn
	key  int64
}

// Key is the advisory lock key for a name.
func Key(name string) int64 {
	h := fnv.New64a()
	h.Write([]byte(name))
	return int64(h.Sum64())
}

// TryAcquire takes the named lock if no one holds it, nil if someone does.
func TryAcquire(ctx context.Context, pool *pgxpool.Pool, name string) (*Lock, error) {
	conn, err := pool.Acquire(ctx)
	if err != nil {
		return nil, err
	}
	key := Key(name)
	var held bool
	if err := conn.QueryRow(ctx, "SELECT pg_try_advisory_lock($1)", key).Scan(&held); err != nil {
		conn.Release()
		return nil, fmt.Errorf("advisory lock %s: %w", name, err)
	}
	if !held {
		conn.Release()
		return nil, nil
	}
	return &Lock{conn: conn, key: key}, nil
}

// Check returns an error if the lock's connection has been lost, and the lock with it.
func (l *Lock) Check(ctx context.Context) error {
	return l.conn.Ping(ctx)
}

// Release gives up the lock.
func (l *Lock) Release(ctx context.Context) {
	_, _ = db.Run(ctx, l.conn, "SELECT pg_advisory_unlock($1)", l.key)
	l.conn.Release()
}
