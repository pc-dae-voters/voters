// Package vacancies records the seats left vacant by their members' deaths, and calls their by-elections, see
// docs/spec/elections.md sections 8.2 and 8.3. Deaths are found whoever recorded them, the simulator or an admin in
// the voters UI. A resignation is recorded by voters-api when an admin calls the by-election.
package vacancies

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/db"
)

// FourthThursdayAfter is the date of a by-election for a seat vacated on the date: the fourth Thursday strictly after
// it.
func FourthThursdayAfter(d time.Time) time.Time {
	days := (int(time.Thursday) - int(d.Weekday()) + 7) % 7
	if days == 0 {
		days = 7
	}
	return d.AddDate(0, 0, days+21)
}

// Manager finds vacancies and calls by-elections.
type Manager struct {
	Pool *pgxpool.Pool
	Log  *slog.Logger
}

type vacancy struct {
	id, constituency int
	name             string
	vacated, today   time.Time
}

// Tick records the deaths of sitting members as vacancies, and calls a by-election for each vacancy without one.
func (m *Manager) Tick(ctx context.Context) (deaths, byElections int, err error) {
	n, err := db.Run(ctx, m.Pool, `
        INSERT INTO vacancies (constituency_id, member_citizen_id, party_code, contest_id, vacated_on, reason)
        SELECT m.constituency_id, m.citizen_id, m.party_code, m.contest_id, c.died, 'DEATH'
        FROM members_on(sim_today()) m JOIN citizen c ON c.id = m.citizen_id
        WHERE c.died IS NOT NULL AND c.died <= sim_today()
          AND NOT EXISTS (SELECT 1 FROM vacancies v WHERE v.contest_id = m.contest_id)`)
	if err != nil {
		return 0, 0, fmt.Errorf("record deaths: %w", err)
	}
	deaths = int(n)
	if deaths > 0 {
		m.Log.InfoContext(ctx, "members died, their seats are vacant", "count", deaths)
	}
	// A declared election that didn't fill the seat, e.g. no one stood, leaves it vacant: call another
	n, err = db.Run(ctx, m.Pool, `
        UPDATE vacancies v SET by_election_id = NULL
        FROM elections e
        WHERE e.id = v.by_election_id AND e.status = 'DECLARED' AND v.filled_on IS NULL`)
	if err != nil {
		return deaths, 0, fmt.Errorf("unfilled vacancies: %w", err)
	}
	if n > 0 {
		m.Log.WarnContext(ctx, "elections declared without filling their seats, calling new ones", "count", n)
	}
	rows, err := m.Pool.Query(ctx, `
        SELECT v.id, v.constituency_id, k.name, v.vacated_on, sim_today()
        FROM vacancies v JOIN constituencies k ON k.id = v.constituency_id
        WHERE v.by_election_id IS NULL AND v.filled_on IS NULL ORDER BY v.id`)
	if err != nil {
		return deaths, 0, err
	}
	open, err := pgx.CollectRows(rows, func(r pgx.CollectableRow) (vacancy, error) {
		var v vacancy
		err := r.Scan(&v.id, &v.constituency, &v.name, &v.vacated, &v.today)
		return v, err
	})
	if err != nil {
		return deaths, 0, err
	}
	for _, v := range open {
		if err := pgx.BeginFunc(ctx, m.Pool, func(tx pgx.Tx) error { return m.callByElection(ctx, tx, v) }); err != nil {
			return deaths, byElections, fmt.Errorf("by-election for %s: %w", v.name, err)
		}
		byElections++
	}
	return deaths, byElections, nil
}

func (m *Manager) callByElection(ctx context.Context, tx pgx.Tx, v vacancy) error {
	// A coming election in the constituency, e.g. a general election, fills the seat
	var pending int
	err := tx.QueryRow(ctx, `
        SELECT e.id FROM elections e JOIN contests ct ON ct.election_id = e.id
        WHERE ct.constituency_id = $1 AND e.status <> 'DECLARED' ORDER BY e.election_date LIMIT 1`,
		v.constituency).Scan(&pending)
	if err == nil {
		_, err = db.Run(ctx, tx, "UPDATE vacancies SET by_election_id = $2 WHERE id = $1", v.id, pending)
		m.Log.InfoContext(ctx, "vacancy filled by a coming election", "constituency", v.name, "election", pending)
		return err
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return err
	}
	date := FourthThursdayAfter(v.vacated)
	if !date.After(v.today) {
		// The clock moved past it, e.g. it was advanced over the death
		date = FourthThursdayAfter(v.today)
	}
	var electionID, contestID int
	if err := tx.QueryRow(ctx, `
        INSERT INTO elections (name, election_date, type, created_by)
        VALUES ($1, $2, 'BY_ELECTION', 'election-manager') RETURNING id`,
		fmt.Sprintf("%s by-election %d", v.name, date.Year()), date).Scan(&electionID); err != nil {
		return err
	}
	if err := tx.QueryRow(ctx, "INSERT INTO contests (election_id, constituency_id) VALUES ($1, $2) RETURNING id",
		electionID, v.constituency).Scan(&contestID); err != nil {
		return err
	}
	if _, err := db.Run(ctx, tx, `
        INSERT INTO candidates (contest_id, party_code, nominated_by) VALUES ($1, 'INVALID', 'simulator')`, contestID); err != nil {
		return err
	}
	if _, err := db.Run(ctx, tx, "UPDATE vacancies SET by_election_id = $2 WHERE id = $1", v.id, electionID); err != nil {
		return err
	}
	m.Log.InfoContext(ctx, "by-election called", "constituency", v.name, "date", date.Format(time.DateOnly), "election", electionID)
	return nil
}
