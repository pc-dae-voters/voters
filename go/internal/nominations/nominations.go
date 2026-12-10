// Package nominations nominates candidates for the simulator, see docs/spec/elections.md section 9 (D13). From the
// nomination deadline until polling day, the worker that owns a SCHEDULED contest's constituency adds, for each party
// in the constituency's latest declared contest, its previous candidate if they still qualify, or a random eligible
// voter in their place. Parties that already have a candidate, e.g. from an admin, are skipped; independents are
// carried forward keeping their number.
package nominations

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
	"github.com/pc-dae-voters/voters/go/internal/worker"
)

const (
	independent = "IND"
	invalid     = "INVALID"
)

// electors are the citizens who can stand in a constituency on a date, $1 the constituency, $2 the date and $3 the
// election: alive, at least 18, British or naturalised, registered at an address in the constituency, not excluded
// from the simulator and not already standing in the election.
const electors = `
    SELECT v.citizen_id FROM voters v
    JOIN address_constituencies ac ON ac.address_id = v.address_id AND ac.constituency_id = $1
    JOIN citizen c ON c.id = v.citizen_id
    JOIN citizen_status cs ON cs.id = c.status_id AND cs.code IN ('B', 'N')
    WHERE v.registration_date <= $2 AND (c.died IS NULL OR c.died > $2)
      AND (SELECT min(b.date) FROM births b WHERE b.citizen_id = c.id) <= $2::date - INTERVAL '18 years'
      AND NOT EXISTS (SELECT 1 FROM sim_excluded_citizens x WHERE x.citizen_id = c.id)
      AND NOT EXISTS (SELECT 1 FROM candidates k JOIN contests kc ON kc.id = k.contest_id
                      WHERE kc.election_id = $3 AND k.citizen_id = c.id)`

// Applies reports whether the simulator nominates for an election of the type, by nominations.autoFill.
func Applies(autoFill, electionType string) bool {
	switch autoFill {
	case "NONE":
		return false
	case "NATIONAL", "BY_ELECTION":
		return autoFill == electionType
	default:
		return true
	}
}

// Step is the daily task's nominations step.
func Step() worker.Step {
	return worker.Step{Name: "nominations", Run: func(ctx context.Context, tx pgx.Tx, t *worker.Task, counts worker.Counts) error {
		n, err := Run(ctx, tx, t.Date, t.Constituencies, t.Config)
		counts["nominations"] += n
		return err
	}}
}

type contest struct {
	id, constituency, election int
}

type previous struct {
	party   string
	citizen int
}

// Run nominates candidates in the constituencies' contests whose nominations are open on the day, returning how many.
// The election may already be OPEN when the days are processed behind the clock, e.g. after it was advanced; voting
// waits for them, see the voting package.
func Run(ctx context.Context, tx pgx.Tx, day time.Time, constituencies []int, cfg simconfig.Config) (int, error) {
	daysBefore := cfg.Int("nominations.daysBefore", 19)
	autoFill := cfg.String("nominations.autoFill", "NATIONAL_AND_BY_ELECTION")
	if autoFill == "NONE" || len(constituencies) == 0 {
		return 0, nil
	}
	rows, err := tx.Query(ctx, `
        SELECT ct.id, ct.constituency_id, e.id, e.type FROM contests ct
        JOIN elections e ON e.id = ct.election_id AND e.status IN ('SCHEDULED', 'OPEN')
        WHERE ct.constituency_id = ANY($1) AND $2::date >= e.election_date - $3::int AND $2::date < e.election_date
          AND NOT EXISTS (SELECT 1 FROM candidates c WHERE c.contest_id = ct.id AND c.nominated_by = 'simulator' AND c.party_code <> 'INVALID')
        ORDER BY ct.id`, constituencies, day, daysBefore)
	if err != nil {
		return 0, err
	}
	var contests []contest
	for rows.Next() {
		var c contest
		var typ string
		if err := rows.Scan(&c.id, &c.constituency, &c.election, &typ); err != nil {
			rows.Close()
			return 0, err
		}
		if Applies(autoFill, typ) {
			contests = append(contests, c)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return 0, err
	}
	total := 0
	for _, c := range contests {
		n, err := nominate(ctx, tx, day, c)
		if err != nil {
			return total, fmt.Errorf("contest %d: %w", c.id, err)
		}
		total += n
	}
	return total, nil
}

func nominate(ctx context.Context, tx pgx.Tx, day time.Time, c contest) (int, error) {
	// The previous candidates, from the constituency's latest declared contest that elected someone
	rows, err := tx.Query(ctx, `
        SELECT k.party_code, k.citizen_id FROM candidates k
        WHERE k.contest_id = (
            SELECT ct.id FROM contests ct JOIN elections e ON e.id = ct.election_id AND e.status = 'DECLARED'
            WHERE ct.constituency_id = $1 AND e.id <> $2 AND ct.winner_candidate_id IS NOT NULL
              AND e.election_date < (SELECT election_date FROM elections WHERE id = $2)
            ORDER BY e.election_date DESC, ct.id DESC LIMIT 1)
          AND k.party_code <> 'INVALID'
        ORDER BY k.id`, c.constituency, c.election)
	if err != nil {
		return 0, err
	}
	prev, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (previous, error) {
		var p previous
		return p, r.Scan(&p.party, &p.citizen)
	})
	if err != nil {
		return 0, err
	}

	// The parties already standing, e.g. nominated by an admin
	rows, err = tx.Query(ctx, "SELECT party_code FROM candidates WHERE contest_id = $1", c.id)
	if err != nil {
		return 0, err
	}
	existing, err := pgx.CollectRows(rows, pgx.RowTo[string])
	if err != nil {
		return 0, err
	}
	standing := map[string]int{}
	for _, p := range existing {
		standing[p]++
	}

	// The outgoing member, whose death or resignation caused the by-election, is replaced
	outgoing := map[int]bool{}
	rows, err = tx.Query(ctx, "SELECT member_citizen_id FROM vacancies WHERE by_election_id = $1 AND member_citizen_id IS NOT NULL",
		c.election)
	if err != nil {
		return 0, err
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int])
	if err != nil {
		return 0, err
	}
	for _, id := range ids {
		outgoing[id] = true
	}

	added := 0
	for _, p := range prev {
		if p.party == invalid {
			continue
		}
		if standing[p.party] > 0 {
			// Each party once; independents up to their previous number
			standing[p.party]--
			continue
		}
		citizen := 0
		if !outgoing[p.citizen] {
			err := tx.QueryRow(ctx, electors+" AND v.citizen_id = $4 LIMIT 1", c.constituency, day, c.election, p.citizen).
				Scan(&citizen)
			if err != nil && !errors.Is(err, pgx.ErrNoRows) {
				return added, err
			}
		}
		if citizen == 0 {
			err := tx.QueryRow(ctx, electors+" ORDER BY random() LIMIT 1", c.constituency, day, c.election).Scan(&citizen)
			if errors.Is(err, pgx.ErrNoRows) {
				// No one left to stand
				continue
			}
			if err != nil {
				return added, err
			}
		}
		n, err := db.Run(ctx, tx, `
            INSERT INTO candidates (contest_id, party_code, citizen_id, nominated_by) VALUES ($1, $2, $3, 'simulator')
            ON CONFLICT DO NOTHING`, c.id, p.party, citizen)
		if err != nil {
			return added, err
		}
		added += int(n)
	}
	return added, nil
}
