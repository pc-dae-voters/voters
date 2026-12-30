// Package elections moves elections through their statuses, see docs/spec/elections.md section 8.1:
//
//   - SCHEDULED to OPEN on polling day, counting each contest's electorate
//   - OPEN to CLOSED when the polls close, holding the election row FOR UPDATE, so ballots being cast, which hold it FOR
//     SHARE, finish first and none are cast after
//   - CLOSED to DECLARED, counting the votes and choosing each contest's winner, a tie decided by lot
//
// Each change is a transaction that checks the status it changes from, so running it twice, or after a restart, has
// the same result.
package elections

import (
	"context"
	"fmt"
	"log/slog"
	"math/rand/v2"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/db"
)

// electorateSQL counts each contest's registered, eligible electors on polling day: British or naturalised citizens,
// alive and at least 18, registered by then at an address in the constituency (D4).
const electorateSQL = `
WITH e AS (SELECT id, election_date FROM elections WHERE id = $1),
electors AS (
    SELECT ac.constituency_id, count(*) AS n
    FROM e, voters v
    JOIN address_constituencies ac ON ac.address_id = v.address_id
    JOIN citizen c ON c.id = v.citizen_id
    JOIN citizen_status cs ON cs.id = c.status_id
    WHERE v.registration_date <= e.election_date
      AND (c.died IS NULL OR c.died > e.election_date)
      AND cs.code IN ('B', 'N')
      AND (SELECT min(b.date) FROM births b WHERE b.citizen_id = c.id) <= e.election_date - INTERVAL '18 years'
      AND ac.constituency_id IN (SELECT constituency_id FROM contests WHERE election_id = $1)
    GROUP BY ac.constituency_id
)
UPDATE contests ct SET electorate = COALESCE((SELECT n FROM electors WHERE electors.constituency_id = ct.constituency_id), 0)
WHERE ct.election_id = $1`

// Manager changes the elections' statuses.
type Manager struct {
	Pool *pgxpool.Pool
	Log  *slog.Logger
	// Changed is called with the new status after each change, e.g. to count them
	Changed func(status string)
}

type step struct {
	name string
	due  string
	run  func(context.Context, pgx.Tx, int) error
	to   string
}

// Tick makes the status changes that are due at the virtual time, returning how many it made.
func (m *Manager) Tick(ctx context.Context) (int, error) {
	changes := 0
	steps := []step{
		{"open", `SELECT id FROM elections WHERE status = 'SCHEDULED' AND election_date <= sim_today() ORDER BY id`, m.open, "OPEN"},
		{"close", `SELECT id FROM elections WHERE status = 'OPEN' AND sim_now() >= election_date + polls_close ORDER BY id`, m.close, "CLOSED"},
		{"declare", `SELECT id FROM elections WHERE status = 'CLOSED' ORDER BY id`, m.declare, "DECLARED"},
	}
	for _, s := range steps {
		rows, err := m.Pool.Query(ctx, s.due)
		if err != nil {
			return changes, fmt.Errorf("elections to %s: %w", s.name, err)
		}
		ids, err := pgx.CollectRows(rows, pgx.RowTo[int])
		if err != nil {
			return changes, fmt.Errorf("elections to %s: %w", s.name, err)
		}
		for _, id := range ids {
			change := s.run
			if err := pgx.BeginFunc(ctx, m.Pool, func(tx pgx.Tx) error { return change(ctx, tx, id) }); err != nil {
				return changes, fmt.Errorf("%s election %d: %w", s.name, id, err)
			}
			changes++
			if m.Changed != nil {
				m.Changed(s.to)
			}
		}
	}
	return changes, nil
}

// lock locks the election row and returns its status and name, the caller skips the change if it has moved on.
func lock(ctx context.Context, tx pgx.Tx, id int) (status, name string, err error) {
	err = tx.QueryRow(ctx, "SELECT status, name FROM elections WHERE id = $1 FOR UPDATE", id).Scan(&status, &name)
	return status, name, err
}

func (m *Manager) open(ctx context.Context, tx pgx.Tx, id int) error {
	status, name, err := lock(ctx, tx, id)
	if err != nil || status != "SCHEDULED" {
		return err
	}
	if _, err := db.Run(ctx, tx, electorateSQL, id); err != nil {
		return fmt.Errorf("count the electorate: %w", err)
	}
	var uncontested int
	if err := tx.QueryRow(ctx, `
        SELECT count(*) FROM contests ct WHERE ct.election_id = $1 AND NOT EXISTS
            (SELECT 1 FROM candidates c WHERE c.contest_id = ct.id AND c.party_code <> 'INVALID')`, id).Scan(&uncontested); err != nil {
		return err
	}
	if uncontested > 0 {
		m.Log.WarnContext(ctx, "contests without candidates", "election", name, "count", uncontested)
	}
	if _, err := db.Run(ctx, tx, "UPDATE elections SET status = 'OPEN', opened_at = sim_now() WHERE id = $1", id); err != nil {
		return err
	}
	var electorate int64
	if err := tx.QueryRow(ctx, "SELECT COALESCE(sum(electorate), 0) FROM contests WHERE election_id = $1", id).Scan(&electorate); err != nil {
		return err
	}
	m.Log.InfoContext(ctx, "polls open", "election", name, "id", id, "electorate", electorate)
	return nil
}

func (m *Manager) close(ctx context.Context, tx pgx.Tx, id int) error {
	status, name, err := lock(ctx, tx, id)
	if err != nil || status != "OPEN" {
		return err
	}
	if _, err := db.Run(ctx, tx, "UPDATE elections SET status = 'CLOSED', closed_at = sim_now() WHERE id = $1", id); err != nil {
		return err
	}
	m.Log.InfoContext(ctx, "polls closed", "election", name, "id", id)
	return nil
}

// Candidate is a candidate's votes, for choosing the winner.
type Candidate struct {
	ID    int
	Party string
	Votes int
}

// Winner is the candidate with the most votes, apart from INVALID, a tie decided by lot, seeded by the contest so the
// result is the same if the declaration is repeated. ok is false if there are no valid candidates or votes, tie if there
// was a tie.
func Winner(contestID int, candidates []Candidate) (winner Candidate, tie bool, ok bool) {
	var top []Candidate
	for _, c := range candidates {
		if c.Party == "INVALID" {
			continue
		}
		switch {
		case len(top) == 0 || c.Votes > top[0].Votes:
			top = []Candidate{c}
		case c.Votes == top[0].Votes:
			top = append(top, c)
		}
	}
	if len(top) == 0 || top[0].Votes == 0 {
		// No candidates, or no valid votes, e.g. the clock was advanced over polling day: no one is elected
		return Candidate{}, false, false
	}
	if len(top) == 1 {
		return top[0], false, true
	}
	r := rand.New(rand.NewPCG(uint64(contestID), 0x766f74657273))
	return top[r.IntN(len(top))], true, true
}

func (m *Manager) declare(ctx context.Context, tx pgx.Tx, id int) error {
	status, name, err := lock(ctx, tx, id)
	if err != nil || status != "CLOSED" {
		return err
	}
	if _, err := db.Run(ctx, tx, `
        UPDATE candidates SET votes = 0 WHERE contest_id IN (SELECT id FROM contests WHERE election_id = $1)`, id); err != nil {
		return fmt.Errorf("count the votes: %w", err)
	}
	if _, err := db.Run(ctx, tx, `
        UPDATE candidates c SET votes = n.votes
        FROM (SELECT v.candidate_id, count(*) AS votes FROM votes v JOIN contests ct ON ct.id = v.contest_id
              WHERE ct.election_id = $1 GROUP BY v.candidate_id) n
        WHERE c.id = n.candidate_id`, id); err != nil {
		return fmt.Errorf("count the votes: %w", err)
	}
	rows, err := tx.Query(ctx, `
        SELECT c.contest_id, c.id, c.party_code, c.votes FROM candidates c JOIN contests ct ON ct.id = c.contest_id
        WHERE ct.election_id = $1 ORDER BY c.contest_id, c.id`, id)
	if err != nil {
		return err
	}
	contests := map[int][]Candidate{}
	var order []int
	for rows.Next() {
		var contest int
		var c Candidate
		if err := rows.Scan(&contest, &c.ID, &c.Party, &c.Votes); err != nil {
			rows.Close()
			return err
		}
		if _, seen := contests[contest]; !seen {
			order = append(order, contest)
		}
		contests[contest] = append(contests[contest], c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	declared := 0
	for _, contest := range order {
		winner, tie, ok := Winner(contest, contests[contest])
		if !ok {
			m.Log.WarnContext(ctx, "contest has no candidates or no valid votes, no one is elected", "election", name, "contest", contest)
			continue
		}
		if tie {
			m.Log.InfoContext(ctx, "tie decided by lot", "election", name, "contest", contest, "winner", winner.ID, "votes", winner.Votes)
		}
		if _, err := db.Run(ctx, tx, "UPDATE contests SET winner_candidate_id = $2 WHERE id = $1", contest, winner.ID); err != nil {
			return err
		}
		// The seat is filled from the declaration
		if _, err := db.Run(ctx, tx, `
            UPDATE vacancies v SET filled_on = sim_today()
            FROM contests ct WHERE ct.id = $1 AND v.constituency_id = ct.constituency_id AND v.filled_on IS NULL`,
			contest); err != nil {
			return err
		}
		declared++
	}
	if _, err := db.Run(ctx, tx, "UPDATE elections SET status = 'DECLARED', declared_at = sim_now() WHERE id = $1", id); err != nil {
		return err
	}
	m.Log.InfoContext(ctx, "declared", "election", name, "id", id, "contests", declared)
	return nil
}
