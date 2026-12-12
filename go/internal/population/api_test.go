package population

import (
	"context"
	"encoding/json"
	"log/slog"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"reflect"
	"testing"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/votersapi"
)

func TestTrim(t *testing.T) {
	for _, c := range []struct {
		quotas []int32
		n      int
		want   []int32
	}{
		{[]int32{1, 2, 3}, 0, []int32{1, 2, 3}},
		{[]int32{1, 2, 3}, 2, []int32{1, 2, 1}},
		{[]int32{1, 2, 3}, 4, []int32{1, 1, 0}},
		{[]int32{1, 2, 3}, 9, []int32{0, 0, 0}},
	} {
		q := append([]int32(nil), c.quotas...)
		trim(q, c.n)
		if !reflect.DeepEqual(q, c.want) {
			t.Errorf("trim(%v, %d) = %v, want %v", c.quotas, c.n, q, c.want)
		}
	}
}

func TestLeft(t *testing.T) {
	d := &day{done: map[string]int{"births": 3}}
	if got := d.left("births", 5); got != 2 {
		t.Errorf("left births = %d, want 2", got)
	}
	if got := d.left("births", 2); got != 0 {
		t.Errorf("left births = %d, want 0", got)
	}
	if got := d.left("moves", 4); got != 4 {
		t.Errorf("left moves = %d, want 4", got)
	}
}

// TestCall checks refusals are skipped and other failures are errors, and that an update is a GET then a PUT with
// the record changed.
func TestCall(t *testing.T) {
	var put map[string]any
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/api/auth/login":
			_, _ = w.Write([]byte(`{"token":"t"}`))
		case r.URL.Path == "/api/voters/7" && r.Method == http.MethodGet:
			_, _ = w.Write([]byte(`{"id":7,"citizenId":12345678,"addressId":1,"openRegister":true,"registrationDate":"2020-01-01"}`))
		case r.URL.Path == "/api/voters/7" && r.Method == http.MethodPut:
			put = map[string]any{}
			_ = jsonDecode(r, &put)
			_, _ = w.Write([]byte(`{}`))
		case r.URL.Path == "/api/voters/8":
			w.WriteHeader(http.StatusConflict)
		default:
			w.WriteHeader(http.StatusServiceUnavailable)
		}
	}))
	defer srv.Close()
	d := &day{r: rand.New(rand.NewPCG(1, 2)), date: time.Date(2026, 12, 11, 0, 0, 0, 0, time.UTC),
		api: &API{Session: votersapi.NewSession(votersapi.New(srv.URL, 2), "simulator", "s", nil), Log: slog.Default()}}
	ctx := context.Background()
	if ok, err := d.move(ctx, "/api/voters/7", 99); !ok || err != nil {
		t.Fatalf("move = %v, %v", ok, err)
	}
	if put["addressId"] != float64(99) || put["registrationDate"] != "2026-12-11" || put["citizenId"] != float64(12345678) ||
		put["openRegister"] != true {
		t.Fatalf("PUT %v", put)
	}
	if ok, err := d.move(ctx, "/api/voters/8", 99); ok || err != nil || d.skipped != 1 {
		t.Fatalf("refused move = %v, %v, skipped %d", ok, err, d.skipped)
	}
	if ok, err := d.move(ctx, "/api/voters/9", 99); ok || err == nil {
		t.Fatalf("failed move = %v, %v", ok, err)
	}
}

func jsonDecode(r *http.Request, v any) error {
	return json.NewDecoder(r.Body).Decode(v)
}
