package votersapi

import (
	"context"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
)

// TestSessionSignsInAgain checks a session signs in once, and again when its token's refused.
func TestSessionSignsInAgain(t *testing.T) {
	var mu sync.Mutex
	logins, valid := 0, ""
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		switch r.URL.Path {
		case "/api/auth/login":
			logins++
			valid = "token-" + string(rune('0'+logins))
			_, _ = w.Write([]byte(`{"token":"` + valid + `"}`))
		case "/api/citizens/1":
			if r.Header.Get("Authorization") != "Bearer "+valid {
				w.WriteHeader(http.StatusUnauthorized)
				return
			}
			_, _ = w.Write([]byte(`{"id":1}`))
		}
	}))
	defer srv.Close()
	metrics := map[string]float64{}
	s := NewSession(New(srv.URL, 2), "simulator", "s", func(name string, v float64) { metrics[name] += v })
	ctx := context.Background()
	var out map[string]any
	for range 2 {
		if err := s.Do(ctx, "citizen_get", http.MethodGet, "/api/citizens/1", nil, &out); err != nil {
			t.Fatal(err)
		}
	}
	if logins != 1 {
		t.Fatalf("signed in %d times, want 1", logins)
	}
	// The API forgets the token, e.g. it restarted
	mu.Lock()
	valid = "other"
	mu.Unlock()
	if err := s.Do(ctx, "citizen_get", http.MethodGet, "/api/citizens/1", nil, &out); err != nil {
		t.Fatal(err)
	}
	if logins != 2 {
		t.Fatalf("signed in %d times, want 2", logins)
	}
	if metrics["api_citizen_get_requests_total"] != 4 || metrics["api_citizen_get_errors_total"] != 1 {
		t.Fatalf("metrics %v", metrics)
	}
}
