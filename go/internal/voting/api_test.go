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

	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/testutil"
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
