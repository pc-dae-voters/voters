package voting

import (
	"context"
	"fmt"
	"strconv"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/pc-dae-voters/voters/go/internal/forecast"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

// apiBallot is a vote to cast through the voters API.
type apiBallot struct {
	contest   openContest
	citizenID int
	candidate int
}

// outcome is how casting an apiBallot went.
type outcome int

const (
	cast outcome = iota
	// skipped: the API refused it as it should, e.g. the polls closed or they can't vote in the contest
	skipped
	failed
)

// String is the outcome's name, as in the api_votes_total metric's label.
func (o outcome) String() string {
	switch o {
	case cast:
		return "cast"
	case skipped:
		return "skipped"
	}
	return "failed"
}

// Share splits budget between the needs in proportion, each at most its need, the total at most budget.
func Share(needs []int64, budget int64) []int64 {
	var total int64
	for _, n := range needs {
		total += n
	}
	shares := make([]int64, len(needs))
	if total == 0 || budget <= 0 {
		return shares
	}
	left := min(budget, total)
	for i, n := range needs {
		shares[i] = min(n, n*min(budget, total)/total)
		left -= shares[i]
	}
	// The remainder to the first with more need
	for i := 0; left > 0 && i < len(needs); i++ {
		extra := min(needs[i]-shares[i], left)
		shares[i] += extra
		left -= extra
	}
	return shares
}

// voteAPI brings the contests towards their targets, up to voting.apiBatch ballots a tick shared between them, by
// signing in each chosen voter to the voters API, getting their ballot and voting, voting.apiConcurrency at a time.
// Ballots not cast in a tick are cast in the following ones, as the targets count the ballots cast.
func (v *Voter) voteAPI(ctx context.Context, contests []openContest, weights map[int]float64, cfg simconfig.Config) (int, error) {
	results := make([]forecast.Result, len(contests))
	needs := make([]int64, len(contests))
	for i, c := range contests {
		res, need, err := v.shortfall(ctx, c, weights, cfg)
		if err != nil {
			return 0, fmt.Errorf("contest %d: %w", c.id, err)
		}
		results[i], needs[i] = res, need
	}
	shares := Share(needs, int64(max(cfg.Int("voting.apiBatch", 500), 1)))
	var ballots []apiBallot
	for i, c := range contests {
		if shares[i] == 0 {
			continue
		}
		citizens, err := v.chooseVoters(ctx, c, shares[i])
		if err != nil {
			return 0, fmt.Errorf("contest %d: %w", c.id, err)
		}
		v.mu.Lock()
		for _, id := range citizens {
			ballots = append(ballots, apiBallot{contest: c, citizenID: id, candidate: forecast.Choose(v.rand, results[i])})
		}
		v.mu.Unlock()
	}
	if len(ballots) == 0 {
		return 0, nil
	}
	// Each ballot is a trace of its own, linked to this span, as a tick's hundreds of ballots, with voters-api's spans,
	// would be too big a trace
	ctx, span := tracing.Tracer().Start(ctx, "vote through the voters API",
		trace.WithAttributes(attribute.Int("sim.ballots", len(ballots)), attribute.Int("sim.contests", len(contests))))
	defer span.End()

	start := time.Now()
	outcomes := make([]outcome, len(ballots))
	errs := make([]error, len(ballots))
	work := make(chan int)
	var wg sync.WaitGroup
	for range min(max(cfg.Int("voting.apiConcurrency", 8), 1), 64, len(ballots)) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := range work {
				outcomes[i], errs[i] = v.castAPI(ctx, ballots[i])
			}
		}()
	}
	for i := range ballots {
		work <- i
	}
	close(work)
	wg.Wait()

	counts := map[outcome]int{}
	var firstErr error
	for i, o := range outcomes {
		counts[o]++
		if firstErr == nil && errs[i] != nil {
			firstErr = errs[i]
		}
	}
	if v.Votes != nil {
		v.Votes.WithLabelValues("cast").Add(float64(counts[cast]))
		v.Votes.WithLabelValues("skipped").Add(float64(counts[skipped]))
		v.Votes.WithLabelValues("failed").Add(float64(counts[failed]))
	}
	attrs := []any{"contests", len(contests), "cast", counts[cast], "skipped", counts[skipped], "failed", counts[failed],
		"seconds", time.Since(start).Seconds()}
	if firstErr != nil {
		attrs = append(attrs, "error", firstErr.Error())
	}
	if counts[failed] > 0 {
		v.Log.WarnContext(ctx, "voted through the voters API", attrs...)
	} else {
		v.Log.InfoContext(ctx, "voted through the voters API", attrs...)
	}
	span.SetAttributes(attribute.Int("sim.ballots.cast", counts[cast]), attribute.Int("sim.ballots.skipped", counts[skipped]),
		attribute.Int("sim.ballots.failed", counts[failed]))
	if counts[cast] == 0 && counts[failed] > 0 {
		err := fmt.Errorf("no votes cast through the voters API: %w", firstErr)
		span.SetStatus(codes.Error, err.Error())
		return 0, err
	}
	return counts[cast], nil
}

// chooseVoters picks up to n random eligible voters in the contest who haven't voted and aren't excluded, and have
// their citizen's user, the username their citizen id and the password password-<id>, see sync_citizen_users.
func (v *Voter) chooseVoters(ctx context.Context, c openContest, n int64) ([]int, error) {
	rows, err := v.Pool.Query(ctx, `
        SELECT v.citizen_id `+eligible+`
          AND NOT EXISTS (SELECT 1 FROM ballot_papers bp WHERE bp.contest_id = $3 AND bp.voter_id = v.id)
          AND NOT EXISTS (SELECT 1 FROM sim_excluded_citizens x WHERE x.citizen_id = v.citizen_id)
          AND EXISTS (SELECT 1 FROM users u WHERE u.citizen_id = v.citizen_id AND u.username = v.citizen_id::text)
        ORDER BY random() LIMIT $4`, c.constituency, c.day, c.id, n)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, pgx.RowTo[int])
}

// castAPI signs the voter in, gets their ballot, votes and signs out, timing each call, in a trace of its own, linked
// to the caller's span. The span has the contest, not the citizen.
func (v *Voter) castAPI(ctx context.Context, b apiBallot) (o outcome, err error) {
	ctx, span := tracing.Tracer().Start(ctx, "ballot", trace.WithNewRoot(), trace.WithLinks(trace.LinkFromContext(ctx)),
		trace.WithAttributes(attribute.Int("sim.contest.id", b.contest.id)))
	defer func() {
		span.SetAttributes(attribute.String("sim.ballot.outcome", o.String()))
		if err != nil {
			span.RecordError(err)
			span.SetStatus(codes.Error, err.Error())
		}
		span.End()
	}()
	id := strconv.Itoa(b.citizenID)
	var token string
	err = v.Calls.Timed("login", func() (err error) {
		token, err = v.API.Login(ctx, id, "password-"+id)
		return err
	})
	if err != nil {
		return refused(err, 401)
	}
	defer func() {
		_ = v.Calls.Timed("logout", func() error { return v.API.Logout(ctx, token) })
	}()
	var ballot votersapi.Ballot
	if err := v.Calls.Timed("ballot", func() (err error) {
		ballot, err = v.API.Ballot(ctx, token)
		return err
	}); err != nil {
		return failed, err
	}
	if ballot.ContestID != b.contest.id || !ballot.Open || ballot.Voted {
		return skipped, nil
	}
	if err := v.Calls.Timed("vote", func() error { return v.API.Vote(ctx, token, b.contest.id, b.candidate) }); err != nil {
		return refused(err, 403, 409)
	}
	return cast, nil
}

// refused is skipped if the API answered with one of the statuses, otherwise failed.
func refused(err error, statuses ...int) (outcome, error) {
	status := votersapi.Status(err)
	for _, s := range statuses {
		if status == s {
			return skipped, nil
		}
	}
	return failed, err
}
