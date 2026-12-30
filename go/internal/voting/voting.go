// Package voting casts the simulated ballots on polling day, see docs/spec/elections.md section 10.5. Every tick, each
// of the worker's open contests is brought up to
//
//	target(t) = turnout × eligible electors × profile_cdf(t)
//
// ballots, counting those people cast themselves, for random eligible voters who haven't voted and aren't excluded.
// Each choice is drawn from the contest's forecast, so the result follows the projection.
//
// With voting.mode api, the default when the worker has the voters API's address, each chosen voter signs in to the
// voters API, gets their ballot and votes, as a citizen does, see api.go, so polling day is a load test of the API.
// Otherwise, voting.mode direct, the ballots are inserted in the database.
package voting

import (
	"context"
	"fmt"
	"log/slog"
	"math"
	"math/rand/v2"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/forecast"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/prometheus/client_golang/prometheus"
)

// MaxBatch is the most ballots cast in a contest in one tick, so a tick stays short when the clock jumps.
const MaxBatch = 2000

// eligible are the voters who can vote in a constituency on a date, $1 the constituency and $2 the date.
const eligible = `
    FROM voters v
    JOIN address_constituencies ac ON ac.address_id = v.address_id AND ac.constituency_id = $1
    JOIN citizen c ON c.id = v.citizen_id
    JOIN citizen_status cs ON cs.id = c.status_id AND cs.code IN ('B', 'N')
    WHERE v.registration_date <= $2 AND (c.died IS NULL OR c.died > $2)
      AND (SELECT min(b.date) FROM births b WHERE b.citizen_id = c.id) <= $2::date - INTERVAL '18 years'`

// CDF is the share of polling day's ballots cast by the time, from the hourly weights within polling hours.
func CDF(weights map[int]float64, open, close, now time.Duration) float64 {
	if now <= open {
		return 0
	}
	if now >= close {
		return 1
	}
	total, done := 0.0, 0.0
	for h := int(open.Hours()); time.Duration(h)*time.Hour < close; h++ {
		start := max(time.Duration(h)*time.Hour, open)
		end := min(time.Duration(h+1)*time.Hour, close)
		w := weights[h] * float64(end-start) / float64(time.Hour)
		total += w
		switch {
		case now >= end:
			done += w
		case now > start:
			done += w * float64(now-start) / float64(end-start)
		}
	}
	if total <= 0 {
		// No weights in polling hours: evenly
		return float64(now-open) / float64(close-open)
	}
	return done / total
}

// Target is how many ballots a contest should have by now.
func Target(turnout float64, electors int64, cdf float64) int64 {
	return int64(math.Floor(turnout * float64(electors) * cdf))
}

type election struct {
	in      *forecast.Inputs
	results map[int]forecast.Result // by contest
}

type electorate struct {
	day time.Time
	n   int64
}

// Voter casts a worker's simulated ballots.
type Voter struct {
	Pool *pgxpool.Pool
	Log  *slog.Logger
	// API is the voters API, nil if the worker hasn't its address
	API *votersapi.Client
	// Calls records the calls to the voters API, nil records nothing
	Calls *votersapi.Calls
	// Votes counts the ballots cast through the voters API, by outcome: cast, skipped or failed, nil counts nothing
	Votes *prometheus.CounterVec

	mu        sync.Mutex
	elections map[int]*election
	electors  map[int]electorate // by contest
	rand      *rand.Rand
}

// New is a voter.
func New(pool *pgxpool.Pool, log *slog.Logger) *Voter {
	return &Voter{Pool: pool, Log: log, elections: map[int]*election{}, electors: map[int]electorate{},
		rand: rand.New(rand.NewPCG(uint64(time.Now().UnixNano()), 0x766f746572))}
}

type openContest struct {
	id, constituency, election int
	open, close, now           time.Duration
	day                        time.Time
}

// Vote brings the range's open contests up to their targets, returning how many ballots it cast.
func (v *Voter) Vote(ctx context.Context, shard int, constituencies []int, cfg simconfig.Config) (int, error) {
	if len(constituencies) == 0 {
		return 0, nil
	}
	rows, err := v.Pool.Query(ctx, `
        SELECT ct.id, ct.constituency_id, e.id, e.polls_open, e.polls_close, sim_now()
        FROM contests ct JOIN elections e ON e.id = ct.election_id AND e.status = 'OPEN'
        WHERE ct.constituency_id = ANY($1) AND e.election_date = sim_now()::date
          AND sim_now()::time >= e.polls_open AND sim_now()::time < e.polls_close
          -- Not until the days before polling day are processed, so the candidates are nominated
          AND (SELECT processed_date FROM sim_clock WHERE id = 1) >= e.election_date - 1
        ORDER BY ct.id`, constituencies)
	if err != nil {
		return 0, err
	}
	var contests []openContest
	for rows.Next() {
		var c openContest
		var open, close pgtype.Time
		var now time.Time
		if err := rows.Scan(&c.id, &c.constituency, &c.election, &open, &close, &now); err != nil {
			rows.Close()
			return 0, err
		}
		c.day = time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, time.UTC)
		c.open = time.Duration(open.Microseconds) * time.Microsecond
		c.close = time.Duration(close.Microseconds) * time.Microsecond
		c.now = now.Sub(time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location()))
		contests = append(contests, c)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return 0, err
	}
	v.prune(contests)
	weights := cfg.HourlyWeights()
	if v.API != nil && cfg.String("voting.mode", "api") == "api" {
		return v.voteAPI(ctx, contests, weights, cfg)
	}
	total := 0
	for _, c := range contests {
		n, err := v.voteIn(ctx, c, weights, cfg)
		total += n
		if err != nil {
			return total, fmt.Errorf("contest %d: %w", c.id, err)
		}
	}
	return total, nil
}

// prune forgets elections and contests no longer open.
func (v *Voter) prune(open []openContest) {
	v.mu.Lock()
	defer v.mu.Unlock()
	elections, contests := map[int]bool{}, map[int]bool{}
	for _, c := range open {
		elections[c.election], contests[c.id] = true, true
	}
	for id := range v.elections {
		if !elections[id] {
			delete(v.elections, id)
		}
	}
	for id := range v.electors {
		if !contests[id] {
			delete(v.electors, id)
		}
	}
}

func (v *Voter) forecast(ctx context.Context, electionID int, cfg simconfig.Config) (*election, error) {
	v.mu.Lock()
	e := v.elections[electionID]
	v.mu.Unlock()
	if e != nil {
		return e, nil
	}
	row, err := forecast.LoadElection(ctx, v.Pool, electionID)
	if err != nil {
		return nil, err
	}
	s, err := forecast.LoadSettings(ctx, v.Pool, electionID)
	if err != nil {
		return nil, err
	}
	in, err := forecast.Load(ctx, v.Pool, row, cfg)
	if err != nil {
		return nil, err
	}
	e = &election{in: in, results: map[int]forecast.Result{}}
	for i := range in.Contests {
		e.results[in.Contests[i].ID] = forecast.Forecast(in, &in.Contests[i], s)
	}
	v.mu.Lock()
	v.elections[electionID] = e
	v.mu.Unlock()
	winners := map[string]int{}
	for _, r := range e.results {
		winners[r.Winner]++
	}
	v.Log.InfoContext(ctx, "polling day forecast loaded", "election", electionID, "contests", len(in.Contests), "settings", s,
		"projectedWinners", winners)
	return e, nil
}

func (v *Voter) electorate(ctx context.Context, c openContest) (int64, error) {
	v.mu.Lock()
	cached, ok := v.electors[c.id]
	v.mu.Unlock()
	if ok && cached.day.Equal(c.day) {
		return cached.n, nil
	}
	var n int64
	if err := v.Pool.QueryRow(ctx, "SELECT count(*) "+eligible, c.constituency, c.day).Scan(&n); err != nil {
		return 0, err
	}
	v.mu.Lock()
	v.electors[c.id] = electorate{day: c.day, n: n}
	v.mu.Unlock()
	return n, nil
}

// shortfall is the contest's forecast and how many more ballots it should have by now, 0 if it has enough or no
// candidates.
func (v *Voter) shortfall(ctx context.Context, c openContest, weights map[int]float64, cfg simconfig.Config) (forecast.Result, int64, error) {
	e, err := v.forecast(ctx, c.election, cfg)
	if err != nil {
		return forecast.Result{}, 0, err
	}
	res, ok := e.results[c.id]
	if !ok || len(res.Candidates) == 0 {
		return res, 0, nil
	}
	electors, err := v.electorate(ctx, c)
	if err != nil {
		return res, 0, err
	}
	target := Target(res.Turnout, electors, CDF(weights, c.open, c.close, c.now))
	var cast int64
	if err := v.Pool.QueryRow(ctx, "SELECT count(*) FROM ballot_papers WHERE contest_id = $1", c.id).Scan(&cast); err != nil {
		return res, 0, err
	}
	return res, max(target-cast, 0), nil
}

func (v *Voter) voteIn(ctx context.Context, c openContest, weights map[int]float64, cfg simconfig.Config) (int, error) {
	res, need, err := v.shortfall(ctx, c, weights, cfg)
	if err != nil {
		return 0, err
	}
	need = min(need, MaxBatch)
	if need <= 0 {
		return 0, nil
	}
	n := 0
	err = pgx.BeginFunc(ctx, v.Pool, func(tx pgx.Tx) error {
		// As voters-api: the election must still be open, and stays so until the ballots are in
		var status string
		if err := tx.QueryRow(ctx, "SELECT status FROM elections WHERE id = $1 FOR SHARE", c.election).Scan(&status); err != nil {
			return err
		}
		if status != "OPEN" {
			return nil
		}
		rows, err := tx.Query(ctx, `
            INSERT INTO ballot_papers (contest_id, voter_id, simulated)
            SELECT $3, s.id, true FROM (
                SELECT v.id `+eligible+`
                  AND NOT EXISTS (SELECT 1 FROM ballot_papers bp WHERE bp.contest_id = $3 AND bp.voter_id = v.id)
                  AND NOT EXISTS (SELECT 1 FROM sim_excluded_citizens x WHERE x.citizen_id = v.citizen_id)
                ORDER BY random() LIMIT $4) s
            ON CONFLICT DO NOTHING RETURNING voter_id`, c.constituency, c.day, c.id, need)
		if err != nil {
			return err
		}
		ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
		if err != nil {
			return err
		}
		if len(ids) == 0 {
			return nil
		}
		v.mu.Lock()
		choices := make([]int32, len(ids))
		for i := range ids {
			choices[i] = int32(forecast.Choose(v.rand, res))
		}
		v.mu.Unlock()
		if _, err := db.Run(ctx, tx, "INSERT INTO votes (contest_id, candidate_id) SELECT $1, unnest($2::int[])", c.id, choices); err != nil {
			return err
		}
		n = len(ids)
		return nil
	})
	return n, err
}
