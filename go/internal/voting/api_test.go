package voting

import (
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"reflect"
	"sync"
	"testing"

	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/testutil"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/propagation"
	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/sdk/trace/tracetest"
)

func TestShare(t *testing.T) {
	for _, tc := range []struct {
		needs  []int64
		budget int64
		want   []int64
	}{
		{[]int64{10, 20}, 100, []int64{10, 20}},
		{[]int64{100, 300}, 100, []int64{25, 75}},
		{[]int64{1, 1, 1}, 2, []int64{1, 1, 0}},
		{[]int64{0, 0}, 10, []int64{0, 0}},
		{[]int64{5}, 0, []int64{0}},
	} {
		got := Share(tc.needs, tc.budget)
		if !reflect.DeepEqual(got, tc.want) {
			t.Errorf("Share(%v, %d) = %v, want %v", tc.needs, tc.budget, got, tc.want)
		}
	}
}

// fakeAPI is a voters API: citizen 1 votes, 2 has voted already (409), 3 can't sign in (401), 4 gets a server error
// (500) and 5's ballot is for another contest.
type fakeAPI struct {
	mu     sync.Mutex
	votes  map[string]int
	logins int
}

func (f *fakeAPI) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	user := r.Header.Get("Authorization")
	switch r.Method + " " + r.URL.Path {
	case "POST /api/auth/login":
		var body struct{ Username, Password string }
		_ = json.NewDecoder(r.Body).Decode(&body)
		f.mu.Lock()
		f.logins++
		f.mu.Unlock()
		if body.Username == "3" || body.Password != "password-"+body.Username {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]string{"token": body.Username})
	case "GET /api/ballot":
		contest := 7
		if user == "Bearer 5" {
			contest = 8
		}
		_, _ = io.WriteString(w, `{"contestId":`+map[bool]string{true: "8", false: "7"}[contest == 8]+`,"open":true,"voted":false,"candidates":[{"id":70}]}`)
	case "POST /api/ballot":
		switch user {
		case "Bearer 2":
			w.WriteHeader(http.StatusConflict)
		case "Bearer 4":
			w.WriteHeader(http.StatusInternalServerError)
		default:
			var body struct{ ContestID, CandidateID int }
			_ = json.NewDecoder(r.Body).Decode(&body)
			f.mu.Lock()
			f.votes[user] = body.CandidateID
			f.mu.Unlock()
			w.WriteHeader(http.StatusCreated)
		}
	case "POST /api/auth/logout":
		w.WriteHeader(http.StatusNoContent)
	default:
		w.WriteHeader(http.StatusNotFound)
	}
}

func TestCastAPI(t *testing.T) {
	f := &fakeAPI{votes: map[string]int{}}
	srv := httptest.NewServer(f)
	defer srv.Close()
	calls := votersapi.NewCalls(prometheus.NewRegistry(), "test")
	v := &Voter{Log: slog.New(slog.DiscardHandler), API: votersapi.New(srv.URL, 4), Calls: calls}
	want := map[int]outcome{1: cast, 2: skipped, 3: skipped, 4: failed, 5: skipped}
	for citizen, w := range want {
		got, err := v.castAPI(context.Background(), apiBallot{contest: openContest{id: 7}, citizenID: citizen, candidate: 70})
		if got != w {
			t.Errorf("citizen %d: outcome %d, want %d (error %v)", citizen, got, w, err)
		}
		if (w == failed) != (err != nil) {
			t.Errorf("citizen %d: error %v", citizen, err)
		}
	}
	if !reflect.DeepEqual(f.votes, map[string]int{"Bearer 1": 70}) {
		t.Errorf("votes %v", f.votes)
	}
	logins := testutil.ToFloat64(calls.Requests.WithLabelValues("login"))
	loginErrors := testutil.ToFloat64(calls.Errors.WithLabelValues("login"))
	voteErrors := testutil.ToFloat64(calls.Errors.WithLabelValues("vote"))
	if logins != 5 || loginErrors != 1 || voteErrors != 2 {
		t.Errorf("login requests %g, login errors %g, vote errors %g", logins, loginErrors, voteErrors)
	}
}

// TestCastAPITraces checks each ballot is a trace of its own, linked to the caller's span, and voters-api gets its
// trace context.
func TestCastAPITraces(t *testing.T) {
	recorder := tracetest.NewSpanRecorder()
	previous := otel.GetTracerProvider()
	otel.SetTracerProvider(sdktrace.NewTracerProvider(sdktrace.WithSpanProcessor(recorder)))
	defer otel.SetTracerProvider(previous)
	otel.SetTextMapPropagator(propagation.TraceContext{})

	var mu sync.Mutex
	traces := map[string]bool{}
	f := &fakeAPI{votes: map[string]int{}}
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if tp := r.Header.Get("traceparent"); len(tp) >= 35 {
			mu.Lock()
			traces[tp[3:35]] = true
			mu.Unlock()
		}
		f.ServeHTTP(w, r)
	}))
	defer srv.Close()
	v := &Voter{Log: slog.New(slog.DiscardHandler), API: votersapi.New(srv.URL, 4),
		Calls: votersapi.NewCalls(prometheus.NewRegistry(), "test")}
	ctx, parent := tracing.Tracer().Start(context.Background(), "vote through the voters API")
	if _, err := v.castAPI(ctx, apiBallot{contest: openContest{id: 7}, citizenID: 1, candidate: 70}); err != nil {
		t.Fatal(err)
	}
	parent.End()

	var ballot sdktrace.ReadOnlySpan
	for _, s := range recorder.Ended() {
		if s.Name() == "ballot" {
			ballot = s
		}
	}
	if ballot == nil {
		t.Fatal("no ballot span")
	}
	if ballot.SpanContext().TraceID() == parent.SpanContext().TraceID() || ballot.Parent().IsValid() {
		t.Error("the ballot isn't a trace of its own")
	}
	if len(ballot.Links()) != 1 || ballot.Links()[0].SpanContext.SpanID() != parent.SpanContext().SpanID() {
		t.Errorf("links %v, want the caller's span", ballot.Links())
	}
	for _, kv := range ballot.Attributes() {
		if kv.Key == "sim.ballot.outcome" && kv.Value.AsString() != "cast" {
			t.Errorf("outcome %s", kv.Value.AsString())
		}
	}
	if !traces[ballot.SpanContext().TraceID().String()] || len(traces) != 1 {
		t.Errorf("voters-api got traces %v, want the ballot's, %s", traces, ballot.SpanContext().TraceID())
	}
}
