package forecast

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
)

// Election is an election's row.
type Election struct {
	ID     int
	Name   string
	Date   time.Time
	Type   string
	Status string
}

// ErrNotFound is an election that doesn't exist.
var ErrNotFound = errors.New("election not found")

// LoadElection reads an election.
func LoadElection(ctx context.Context, q db.Querier, id int) (Election, error) {
	e := Election{ID: id}
	err := q.QueryRow(ctx, "SELECT name, election_date, type, status FROM elections WHERE id = $1", id).
		Scan(&e.Name, &e.Date, &e.Type, &e.Status)
	if errors.Is(err, pgx.ErrNoRows) {
		return e, fmt.Errorf("%w: %d", ErrNotFound, id)
	}
	return e, err
}

// LoadSettings reads an election's saved forecast, empty if it has none.
func LoadSettings(ctx context.Context, q db.Querier, id int) (Settings, error) {
	var raw []byte
	err := q.QueryRow(ctx, "SELECT settings::text FROM sim_election_settings WHERE election_id = $1", id).Scan(&raw)
	if errors.Is(err, pgx.ErrNoRows) {
		return Settings{}, nil
	}
	if err != nil {
		return Settings{}, err
	}
	return Parse(raw)
}

// DefaultsFrom are the forecast defaults in the simulator's settings.
func DefaultsFrom(cfg simconfig.Config) Defaults {
	return Defaults{
		Turnout: cfg.Float("voting.defaultTurnout", 0.6),
		Spoilt:  cfg.Float("voting.spoiltShare", 0.003),
		Noise:   cfg.Float("voting.localNoise", 0.02),
	}
}

// Load reads an election's contests, their candidates and baselines, and the national baselines.
func Load(ctx context.Context, q db.Querier, e Election, cfg simconfig.Config) (*Inputs, error) {
	in := &Inputs{ElectionID: e.ID, Defaults: DefaultsFrom(cfg), National: map[string]map[string]float64{}}
	byConstituency := map[int]*Contest{}

	rows, err := q.Query(ctx, `
        SELECT ct.id, ct.constituency_id, k.name, COALESCE(k.nation, ''),
               (SELECT count(*) FROM voters v JOIN address_constituencies ac ON ac.address_id = v.address_id
                WHERE ac.constituency_id = ct.constituency_id)
        FROM contests ct JOIN constituencies k ON k.id = ct.constituency_id
        WHERE ct.election_id = $1 ORDER BY ct.constituency_id`, e.ID)
	if err != nil {
		return nil, fmt.Errorf("contests: %w", err)
	}
	for rows.Next() {
		var c Contest
		if err := rows.Scan(&c.ID, &c.ConstituencyID, &c.Constituency, &c.Nation, &c.Voters); err != nil {
			rows.Close()
			return nil, err
		}
		c.Base = map[string]float64{}
		in.Contests = append(in.Contests, c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for i := range in.Contests {
		byConstituency[in.Contests[i].ConstituencyID] = &in.Contests[i]
	}
	byContest := map[int]*Contest{}
	for i := range in.Contests {
		byContest[in.Contests[i].ID] = &in.Contests[i]
	}

	rows, err = q.Query(ctx, `
        SELECT c.id, c.contest_id, c.party_code, COALESCE(c.citizen_id, 0),
               TRIM(COALESCE(fn.name, '') || ' ' || COALESCE(sn.name, ''))
        FROM candidates c JOIN contests ct ON ct.id = c.contest_id
        LEFT JOIN citizen z ON z.id = c.citizen_id
        LEFT JOIN first_names fn ON fn.id = z.first_name_id
        LEFT JOIN surnames sn ON sn.id = z.surname_id
        WHERE ct.election_id = $1 ORDER BY c.id`, e.ID)
	if err != nil {
		return nil, fmt.Errorf("candidates: %w", err)
	}
	for rows.Next() {
		var cand Candidate
		var contest int
		if err := rows.Scan(&cand.ID, &contest, &cand.Party, &cand.Citizen, &cand.Name); err != nil {
			rows.Close()
			return nil, err
		}
		if c := byContest[contest]; c != nil {
			c.Candidates = append(c.Candidates, cand)
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}

	// Each constituency's latest declared result that elected someone before this election, by party
	rows, err = q.Query(ctx, `
        WITH base AS (
            SELECT DISTINCT ON (ct.constituency_id) ct.constituency_id, ct.id AS contest_id, ct.winner_candidate_id
            FROM contests ct
            JOIN elections e ON e.id = ct.election_id AND e.status = 'DECLARED' AND e.id <> $1 AND e.election_date < $2
            WHERE ct.constituency_id IN (SELECT constituency_id FROM contests WHERE election_id = $1)
              -- Not one that elected no one, e.g. no one stood
              AND ct.winner_candidate_id IS NOT NULL
            ORDER BY ct.constituency_id, e.election_date DESC, ct.id DESC)
        SELECT b.constituency_id, c.party_code, COALESCE(sum(c.votes), 0), COALESCE(bool_or(c.id = b.winner_candidate_id), false)
        FROM base b JOIN candidates c ON c.contest_id = b.contest_id
        GROUP BY b.constituency_id, c.party_code`, e.ID, e.Date)
	if err != nil {
		return nil, fmt.Errorf("baselines: %w", err)
	}
	votes := map[int]map[string]float64{}
	for rows.Next() {
		var constituency int
		var party string
		var n int64
		var won bool
		if err := rows.Scan(&constituency, &party, &n, &won); err != nil {
			rows.Close()
			return nil, err
		}
		if votes[constituency] == nil {
			votes[constituency] = map[string]float64{}
		}
		votes[constituency][party] += float64(n)
		if c := byConstituency[constituency]; c != nil && won {
			c.PrevWinner = party
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for constituency, byParty := range votes {
		c := byConstituency[constituency]
		if c == nil {
			continue
		}
		c.Base, c.BaseSpoilt = shares(byParty)
	}

	// The latest general election's shares, by nation and in Great Britain
	rows, err = q.Query(ctx, `
        WITH ge AS (
            SELECT id FROM elections WHERE type = 'NATIONAL' AND status = 'DECLARED' AND id <> $1 AND election_date < $2
            ORDER BY election_date DESC LIMIT 1)
        SELECT COALESCE(k.nation, ''), c.party_code, COALESCE(sum(c.votes), 0)
        FROM ge JOIN contests ct ON ct.election_id = ge.id
        JOIN constituencies k ON k.id = ct.constituency_id
        JOIN candidates c ON c.contest_id = ct.id
        GROUP BY 1, 2`, e.ID, e.Date)
	if err != nil {
		return nil, fmt.Errorf("national baselines: %w", err)
	}
	national := map[string]map[string]float64{}
	add := func(region, party string, n float64) {
		if national[region] == nil {
			national[region] = map[string]float64{}
		}
		national[region][party] += n
	}
	for rows.Next() {
		var nation, party string
		var n int64
		if err := rows.Scan(&nation, &party, &n); err != nil {
			rows.Close()
			return nil, err
		}
		add(nation, party, float64(n))
		if r := Region(nation); r != "" {
			add(r, party, float64(n))
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, err
	}
	for region, byParty := range national {
		in.National[region], _ = shares(byParty)
	}
	return in, nil
}

// shares are votes as shares of the valid votes, and the spoilt ballots' share of them all.
func shares(votes map[string]float64) (map[string]float64, float64) {
	out := map[string]float64{}
	valid, spoilt := 0.0, 0.0
	for p, n := range votes {
		if p == Invalid {
			spoilt += n
		} else {
			valid += n
		}
	}
	if valid > 0 {
		for p, n := range votes {
			if p != Invalid {
				out[p] = n / valid
			}
		}
	}
	if valid+spoilt > 0 {
		return out, spoilt / (valid + spoilt)
	}
	return out, 0
}
