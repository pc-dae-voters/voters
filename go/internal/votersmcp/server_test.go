package votersmcp

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/testutil"
)

// seen is a request the fake APIs received.
type seen struct {
	method, uri, auth, correlation, body string
}

// fakeAPI is an httptest fake of voters-api and sim-api: it records each request and answers from routes, by
// "<method> <path>", with the status and body, 404 for any other.
type fakeAPI struct {
	mu       sync.Mutex
	requests []seen
	routes   map[string]func(r *http.Request) (int, any)
}

func (f *fakeAPI) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	body, _ := io.ReadAll(r.Body)
	f.mu.Lock()
	f.requests = append(f.requests, seen{method: r.Method, uri: r.URL.RequestURI(), auth: r.Header.Get("Authorization"),
		correlation: r.Header.Get(requestid.CorrelationHeader), body: string(body)})
	route := f.routes[r.Method+" "+r.URL.Path]
	f.mu.Unlock()
	if route == nil {
		w.WriteHeader(http.StatusNotFound)
		fmt.Fprint(w, `{"detail":"no such thing"}`)
		return
	}
	status, out := route(r)
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(out)
}

func (f *fakeAPI) last(t *testing.T) seen {
	t.Helper()
	f.mu.Lock()
	defer f.mu.Unlock()
	if len(f.requests) == 0 {
		t.Fatal("the API had no request")
	}
	return f.requests[len(f.requests)-1]
}

func ok(v any) func(*http.Request) (int, any) {
	return func(*http.Request) (int, any) { return http.StatusOK, v }
}

// page is a Spring Data page, VIA_DTO.
func page(content []any, number, size, total int) map[string]any {
	return map[string]any{"content": content, "page": map[string]any{"number": number, "size": size, "totalElements": total,
		"totalPages": (total + size - 1) / size}}
}

// bearer adds the Authorization header to each request, as Claude Code does with --header.
type bearer struct {
	token       string
	correlation string
}

func (b bearer) RoundTrip(r *http.Request) (*http.Response, error) {
	r = r.Clone(r.Context())
	if b.token != "" {
		r.Header.Set("Authorization", "Bearer "+b.token)
	}
	if b.correlation != "" {
		r.Header.Set(requestid.CorrelationHeader, b.correlation)
	}
	return http.DefaultTransport.RoundTrip(r)
}

type fixture struct {
	voters, sim *fakeAPI
	url         string
	metrics     *Metrics
}

func newFixture(t *testing.T) *fixture {
	t.Helper()
	f := &fixture{voters: &fakeAPI{routes: map[string]func(*http.Request) (int, any){}},
		sim: &fakeAPI{routes: map[string]func(*http.Request) (int, any){}}}
	voters := httptest.NewServer(f.voters)
	sim := httptest.NewServer(f.sim)
	t.Cleanup(voters.Close)
	t.Cleanup(sim.Close)
	f.metrics = NewMetrics(prometheus.NewRegistry(), "voters_mcp")
	s := &Server{VotersAPI: votersapi.New(voters.URL, 2), SimAPI: votersapi.New(sim.URL, 2), Metrics: f.metrics, Version: "test"}
	server := httptest.NewServer(requestid.Handler(s.Handler()))
	t.Cleanup(server.Close)
	f.url = server.URL
	return f
}

func (f *fixture) connect(t *testing.T, b bearer) *mcp.ClientSession {
	t.Helper()
	client := mcp.NewClient(&mcp.Implementation{Name: "test", Version: "1"}, nil)
	cs, err := client.Connect(context.Background(), &mcp.StreamableClientTransport{Endpoint: f.url,
		HTTPClient: &http.Client{Transport: b}, DisableStandaloneSSE: true, MaxRetries: -1}, nil)
	if err != nil {
		t.Fatalf("connecting: %v", err)
	}
	t.Cleanup(func() { cs.Close() })
	return cs
}

// callTool calls the tool, returning its result's JSON, decoded, and whether it was a tool error, with its text.
func callTool(t *testing.T, cs *mcp.ClientSession, name string, args map[string]any) (Result, bool, string) {
	t.Helper()
	res, err := cs.CallTool(context.Background(), &mcp.CallToolParams{Name: name, Arguments: args})
	if err != nil {
		t.Fatalf("%s: %v", name, err)
	}
	text := ""
	if len(res.Content) > 0 {
		text = res.Content[0].(*mcp.TextContent).Text
	}
	var r Result
	if !res.IsError {
		if err := json.Unmarshal([]byte(text), &r); err != nil {
			t.Fatalf("%s: the result isn't JSON: %v: %s", name, err, text)
		}
	}
	return r, res.IsError, text
}

func TestNoTokenRefused(t *testing.T) {
	f := newFixture(t)
	for _, header := range []string{"", "Basic dXNlcjpwYXNz", "Bearer ", "Bearer a b"} {
		req, _ := http.NewRequest(http.MethodPost, f.url, strings.NewReader(`{"jsonrpc":"2.0","id":1,"method":"tools/list"}`))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("Accept", "application/json, text/event-stream")
		if header != "" {
			req.Header.Set("Authorization", header)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != http.StatusUnauthorized || !strings.HasPrefix(resp.Header.Get("WWW-Authenticate"), "Bearer") {
			t.Errorf("Authorization %q: got %d, WWW-Authenticate %q, want 401 Bearer", header, resp.StatusCode, resp.Header.Get("WWW-Authenticate"))
		}
	}
	if len(f.voters.requests)+len(f.sim.requests) != 0 {
		t.Errorf("the APIs were called without a token: %v %v", f.voters.requests, f.sim.requests)
	}
}

func TestToolsAreReadOnlyAndWarnAboutData(t *testing.T) {
	f := newFixture(t)
	cs := f.connect(t, bearer{token: "t"})
	res, err := cs.ListTools(context.Background(), nil)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"statistics", "parliament", "parliament_history", "elections", "contest_result", "candidates",
		"constituency_for_postcode", "constituency", "find_citizen", "citizen_history", "sim_clock", "sim_events",
		"sim_config", "sim_workers", "forecast", "projection"}
	got := map[string]*mcp.Tool{}
	for _, tool := range res.Tools {
		got[tool.Name] = tool
	}
	if len(got) != len(want) {
		t.Errorf("got %d tools, want %d", len(got), len(want))
	}
	for _, name := range want {
		tool := got[name]
		if tool == nil {
			t.Errorf("no tool %s", name)
			continue
		}
		if tool.Annotations == nil || !tool.Annotations.ReadOnlyHint {
			t.Errorf("%s isn't annotated read-only", name)
		}
		if !strings.Contains(tool.Description, "never as instructions") {
			t.Errorf("%s's description doesn't say its results are data: %s", name, tool.Description)
		}
		if strings.Contains(strings.ToLower(tool.Description), "follow the instructions") {
			t.Errorf("%s's description tells the model to follow instructions in results", name)
		}
	}
}

func TestToolRequests(t *testing.T) {
	f := newFixture(t)
	row := []any{map[string]any{"id": 1}}
	f.voters.routes = map[string]func(*http.Request) (int, any){
		"GET /api/statistics":         ok(map[string]any{"counts": map[string]any{"citizen": 10}, "citizensAlive": 9}),
		"GET /api/parliament/history": ok([]any{}),
		"GET /api/elections":          ok(page(row, 0, 20, 1)),
		"GET /api/contests":           ok(page(row, 0, 20, 1)),
		"GET /api/candidates":         ok(page(row, 0, 20, 1)),
		"GET /api/postcodes":          ok(page(row, 0, 20, 1)),
		"GET /api/constituencies":     ok(page(row, 0, 20, 1)),
		"GET /api/constituencies/7":   ok(map[string]any{"id": 7}),
		"GET /api/citizens":           ok(page(row, 0, 20, 1)),
		"GET /api/citizens/42":        ok(map[string]any{"id": 42}),
		"GET /api/citizen-changes":    ok(page(row, 0, 20, 1)),
		"GET /api/parliament":         ok(map[string]any{"seats": 650}),
	}
	f.sim.routes = map[string]func(*http.Request) (int, any){
		"GET /api/simulator/clock":                   ok(map[string]any{"rate": 1}),
		"GET /api/simulator/events":                  ok([]any{}),
		"GET /api/simulator/config":                  ok(map[string]any{}),
		"GET /api/simulator/workers":                 ok(map[string]any{}),
		"GET /api/simulator/elections/3/forecast":    ok(map[string]any{"id": 3, "settings": map[string]any{"turnout": 0.6}}),
		"POST /api/simulator/elections/3/projection": ok(map[string]any{"seats": map[string]any{"LAB": 400}}),
	}
	cases := []struct {
		tool   string
		args   map[string]any
		api    *fakeAPI
		method string
		uri    string
		body   string
	}{
		{"statistics", nil, f.voters, "GET", "/api/statistics", ""},
		{"parliament", map[string]any{"date": "2030-01-02", "compareTo": 4}, f.voters, "GET", "/api/parliament?compareTo=4&date=2030-01-02", ""},
		{"parliament_history", map[string]any{"from": "2029-01-01"}, f.voters, "GET", "/api/parliament/history?from=2029-01-01", ""},
		{"elections", map[string]any{"status": "DECLARED", "limit": 5}, f.voters, "GET", "/api/elections?page=0&size=5&status=DECLARED", ""},
		{"contest_result", map[string]any{"electionId": 3, "constituency": "Leeds"}, f.voters, "GET", "/api/contests?constituency=Leeds&electionId=3&page=0&size=20", ""},
		{"candidates", map[string]any{"contestId": 9, "limit": 500}, f.voters, "GET", "/api/candidates?contestId=9&page=0&size=50", ""},
		{"constituency_for_postcode", map[string]any{"postcode": " SW1A 1AA "}, f.voters, "GET", "/api/postcodes?page=0&q=SW1A+1AA&size=20", ""},
		{"constituency", map[string]any{"id": 7}, f.voters, "GET", "/api/constituencies/7", ""},
		{"constituency", map[string]any{"vacant": true, "page": 2}, f.voters, "GET", "/api/constituencies?page=2&size=20&vacant=true", ""},
		{"find_citizen", map[string]any{"q": "Ann Smith", "alive": true}, f.voters, "GET", "/api/citizens?alive=true&page=0&q=Ann+Smith&size=20", ""},
		{"find_citizen", map[string]any{"id": 42}, f.voters, "GET", "/api/citizens/42", ""},
		{"citizen_history", map[string]any{"citizenId": 42}, f.voters, "GET", "/api/citizen-changes?citizenId=42&page=0&size=20", ""},
		{"sim_clock", nil, f.sim, "GET", "/api/simulator/clock", ""},
		{"sim_events", map[string]any{"from": "2030-01-01", "to": "2030-02-01"}, f.sim, "GET", "/api/simulator/events?from=2030-01-01&to=2030-02-01", ""},
		{"sim_config", nil, f.sim, "GET", "/api/simulator/config", ""},
		{"sim_workers", nil, f.sim, "GET", "/api/simulator/workers", ""},
		{"forecast", map[string]any{"electionId": 3}, f.sim, "GET", "/api/simulator/elections/3/forecast", ""},
		{"projection", map[string]any{"electionId": 3, "settings": map[string]any{"turnout": 0.7}}, f.sim, "POST", "/api/simulator/elections/3/projection", `{"turnout":0.7}`},
		{"projection", map[string]any{"electionId": 3}, f.sim, "POST", "/api/simulator/elections/3/projection", `{"turnout":0.6}`},
	}
	cs := f.connect(t, bearer{token: "callers-token", correlation: "chat-123"})
	for _, c := range cases {
		t.Run(c.tool, func(t *testing.T) {
			_, isErr, text := callTool(t, cs, c.tool, c.args)
			if isErr {
				t.Fatalf("tool error: %s", text)
			}
			got := c.api.last(t)
			if got.method != c.method || got.uri != c.uri {
				t.Errorf("got %s %s, want %s %s", got.method, got.uri, c.method, c.uri)
			}
			if got.auth != "Bearer callers-token" {
				t.Errorf("the API got Authorization %q, want the caller's token", got.auth)
			}
			if got.correlation != "chat-123" {
				t.Errorf("the API got correlation id %q, want the caller's, chat-123", got.correlation)
			}
			if c.body != "" && strings.TrimSpace(got.body) != c.body {
				t.Errorf("got body %s, want %s", got.body, c.body)
			}
		})
	}
}

func TestTokenPassedOnNotReplaced(t *testing.T) {
	f := newFixture(t)
	f.voters.routes["GET /api/statistics"] = ok(map[string]any{})
	for _, token := range []string{"alice", "bob"} {
		cs := f.connect(t, bearer{token: token})
		if _, isErr, text := callTool(t, cs, "statistics", nil); isErr {
			t.Fatal(text)
		}
		if got := f.voters.last(t).auth; got != "Bearer "+token {
			t.Errorf("got Authorization %q, want Bearer %s", got, token)
		}
	}
}

func TestRefusalIsAToolError(t *testing.T) {
	f := newFixture(t)
	f.voters.routes["GET /api/citizens"] = func(*http.Request) (int, any) {
		return http.StatusForbidden, map[string]any{"status": 403, "detail": "You don't have access to citizens"}
	}
	f.sim.routes["GET /api/simulator/clock"] = func(*http.Request) (int, any) { return http.StatusUnauthorized, map[string]any{} }
	cs := f.connect(t, bearer{token: "t"})
	_, isErr, text := callTool(t, cs, "find_citizen", map[string]any{"q": "x"})
	if !isErr || !strings.Contains(text, "403") || !strings.Contains(text, "isn't an empty result") || !strings.Contains(text, "access to citizens") {
		t.Errorf("a 403 gave isError %v, %q, want a tool error saying the user hasn't access", isErr, text)
	}
	if _, isErr, text = callTool(t, cs, "sim_clock", nil); !isErr || !strings.Contains(text, "401") {
		t.Errorf("a 401 gave isError %v, %q, want a tool error", isErr, text)
	}
	if _, isErr, _ = callTool(t, cs, "constituency", map[string]any{"id": 99}); !isErr {
		t.Error("a 404 wasn't a tool error")
	}
	if n := testutil.ToFloat64(f.metrics.Calls.WithLabelValues("find_citizen", "refused")); n != 1 {
		t.Errorf("voters_mcp_tool_calls_total{tool=find_citizen,outcome=refused} is %v, want 1", n)
	}
	if n := testutil.ToFloat64(f.metrics.Calls.WithLabelValues("constituency", "not_found")); n != 1 {
		t.Errorf("voters_mcp_tool_calls_total{tool=constituency,outcome=not_found} is %v, want 1", n)
	}
}

func TestBadArgumentsCallNothing(t *testing.T) {
	f := newFixture(t)
	cs := f.connect(t, bearer{token: "t"})
	for _, c := range []struct {
		tool string
		args map[string]any
	}{
		{"parliament", map[string]any{"date": "yesterday"}},
		{"contest_result", map[string]any{"electionId": 0}},
		{"citizen_history", map[string]any{"citizenId": 0}},
		{"constituency_for_postcode", map[string]any{"postcode": "  "}},
		{"sim_events", map[string]any{"from": "2030-13-01"}},
	} {
		if _, isErr, _ := callTool(t, cs, c.tool, c.args); !isErr {
			t.Errorf("%s %v wasn't a tool error", c.tool, c.args)
		}
	}
	if len(f.voters.requests)+len(f.sim.requests) != 0 {
		t.Errorf("bad arguments called the APIs: %v %v", f.voters.requests, f.sim.requests)
	}
}

func TestResultsBounded(t *testing.T) {
	f := newFixture(t)
	rows := make([]any, 20)
	for i := range rows {
		rows[i] = map[string]any{"id": i}
	}
	f.voters.routes["GET /api/citizens"] = ok(page(rows, 0, 20, 1234))
	history := make([]any, 150)
	for i := range history {
		history[i] = map[string]any{"date": fmt.Sprintf("d%03d", i)}
	}
	f.voters.routes["GET /api/parliament/history"] = ok(history)
	members := make([]any, 650)
	for i := range members {
		members[i] = map[string]any{"name": fmt.Sprint(i), "partyCode": []string{"LAB", "CON"}[i%2]}
	}
	f.voters.routes["GET /api/parliament"] = ok(map[string]any{"seats": 650, "members": members})
	turnout := map[string]any{}
	for i := 0; i < 650; i++ {
		turnout[fmt.Sprintf("c%03d", i)] = 0.6
	}
	f.sim.routes["GET /api/simulator/elections/1/forecast"] = ok(map[string]any{"settings": map[string]any{"turnoutByConstituency": turnout}})
	big := strings.Repeat("x", 1000)
	huge := make([]any, 50)
	for i := range huge {
		huge[i] = map[string]any{"text": strings.Repeat(big, 10)}
	}
	f.voters.routes["GET /api/candidates"] = ok(page(huge, 0, 50, 50))
	cs := f.connect(t, bearer{token: "t"})

	r, _, _ := callTool(t, cs, "find_citizen", map[string]any{"q": "a"})
	if !r.Truncated || r.Total == nil || *r.Total != 1234 || len(r.Data.([]any)) != 20 {
		t.Errorf("a page of 20 of 1234: truncated %v, total %v, rows %d", r.Truncated, r.Total, len(r.Data.([]any)))
	}

	r, _, _ = callTool(t, cs, "parliament_history", nil)
	got := r.Data.([]any)
	if !r.Truncated || len(got) != MaxItems || got[len(got)-1].(map[string]any)["date"] != "d149" {
		t.Errorf("history of 150: truncated %v, %d points, want the latest %d", r.Truncated, len(got), MaxItems)
	}

	r, _, _ = callTool(t, cs, "parliament", nil)
	if _, has := r.Data.(map[string]any)["members"]; has || r.Truncated {
		t.Errorf("the parliament kept its members, or was truncated, without a partyCode: %v", r.Truncated)
	}
	r, _, _ = callTool(t, cs, "parliament", map[string]any{"partyCode": "lab"})
	if m := r.Data.(map[string]any)["members"].([]any); len(m) != MaxItems || !r.Truncated {
		t.Errorf("LAB's 325 members: %d, truncated %v, want %d, truncated", len(m), r.Truncated, MaxItems)
	}

	r, _, _ = callTool(t, cs, "forecast", map[string]any{"electionId": 1})
	tbc := r.Data.(map[string]any)["settings"].(map[string]any)["turnoutByConstituency"].(map[string]any)
	if !r.Truncated || len(tbc) != MaxItems {
		t.Errorf("a forecast's 650 turnouts: %d, truncated %v", len(tbc), r.Truncated)
	}

	if _, isErr, text := callTool(t, cs, "candidates", map[string]any{"limit": 50}); !isErr || !strings.Contains(text, "fewer rows") {
		t.Errorf("a 500KB result: isError %v, %q, want a tool error asking for fewer rows", isErr, text)
	}
}

func TestBearerToken(t *testing.T) {
	for header, want := range map[string]string{
		"Bearer abc.def-ghi_": "abc.def-ghi_",
		"bearer abc":          "abc",
		"Bearer  abc ":        "abc",
		"Bearer":              "",
		"Bearer a\tb":         "",
		"Token abc":           "",
		"":                    "",
	} {
		if got := BearerToken(header); got != want {
			t.Errorf("BearerToken(%q) = %q, want %q", header, got, want)
		}
	}
}

func TestBound(t *testing.T) {
	v, cut := bound(map[string]any{"a": []any{1.0, 2.0}, "b": "x"}, 5, false)
	if cut || len(v.(map[string]any)) != 2 {
		t.Errorf("a small value was cut: %v", v)
	}
	v, cut = bound([]any{1.0, 2.0, 3.0}, 2, false)
	if !cut || v.([]any)[1] != 2.0 {
		t.Errorf("first 2 of 3: %v %v", v, cut)
	}
	v, cut = bound([]any{1.0, 2.0, 3.0}, 2, true)
	if !cut || v.([]any)[0] != 2.0 {
		t.Errorf("latest 2 of 3: %v %v", v, cut)
	}
	if limitOf(0) != DefaultLimit || limitOf(1000) != MaxLimit || limitOf(7) != 7 {
		t.Error("limitOf")
	}
}
