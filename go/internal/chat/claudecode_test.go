//go:build claudecode

// Tests of the chat with the real Claude Code, CLAUDE_BIN or claude on the PATH, against a fake of the Claude API, a
// fake voters-api and the real voters-mcp: Claude Code refuses a built-in tool, calls voters-mcp's tools with the
// user's token, and the answer streams. Run by CI's chat job, see .github/workflows/ci.yaml:
//
//	go test -tags claudecode ./internal/chat/
package chat

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/pc-dae-voters/voters/go/internal/votersmcp"
	"github.com/prometheus/client_golang/prometheus"
)

// fakeClaudeAPI answers Claude Code's Messages API requests from a script: the chat's requests, those with its system
// prompt, are answered by step, by the last tool result, any other, e.g. a title, with a short text.
type fakeClaudeAPI struct {
	mu sync.Mutex
	// results are the tool results Claude Code sent, by tool name, and errors whether each was an error
	results map[string]string
	errors  map[string]bool
	// requests are the chat's requests' bodies
	requests []string
	// step answers the chat's request, given the names of the tools whose results it has, in order
	step func(done []string) []block
	// status, if set, is the HTTP status and body every request gets
	status int
	body   string
}

// block is a content block of a fake answer: text, or a tool call.
type block struct {
	text, tool, input string
}

func (f *fakeClaudeAPI) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if !strings.HasPrefix(r.URL.Path, "/v1/messages") {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	if f.status != 0 {
		w.Header().Set("Content-Type", "application/json")
		w.WriteHeader(f.status)
		fmt.Fprint(w, f.body)
		return
	}
	body, _ := io.ReadAll(r.Body)
	var req struct {
		Stream   bool            `json:"stream"`
		System   json.RawMessage `json:"system"`
		Messages []struct {
			Role    string          `json:"role"`
			Content json.RawMessage `json:"content"`
		} `json:"messages"`
	}
	_ = json.Unmarshal(body, &req)
	answer := []block{{text: "ok"}}
	if strings.Contains(string(req.System), "synthetic UK voter register") {
		f.mu.Lock()
		f.requests = append(f.requests, string(body))
		// The tools called so far, from the tool_use blocks, and their results
		names := map[string]string{}
		var done []string
		for _, m := range req.Messages {
			var blocks []struct {
				Type      string          `json:"type"`
				ID        string          `json:"id"`
				Name      string          `json:"name"`
				ToolUseID string          `json:"tool_use_id"`
				IsError   bool            `json:"is_error"`
				Content   json.RawMessage `json:"content"`
			}
			if json.Unmarshal(m.Content, &blocks) != nil {
				continue
			}
			for _, b := range blocks {
				switch b.Type {
				case "tool_use":
					names[b.ID] = b.Name
				case "tool_result":
					name := names[b.ToolUseID]
					done = append(done, name)
					f.results[name] = string(b.Content)
					f.errors[name] = b.IsError
				}
			}
		}
		answer = f.step(done)
		f.mu.Unlock()
	}
	if !req.Stream {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(map[string]any{"id": "msg_fake", "type": "message", "role": "assistant",
			"model": "claude-fake", "content": []any{map[string]any{"type": "text", "text": "ok"}},
			"stop_reason": "end_turn", "usage": map[string]any{"input_tokens": 5, "output_tokens": 1}})
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	event := func(name string, data map[string]any) {
		data["type"] = name
		b, _ := json.Marshal(data)
		fmt.Fprintf(w, "event: %s\ndata: %s\n\n", name, b)
	}
	event("message_start", map[string]any{"message": map[string]any{"id": "msg_fake", "type": "message", "role": "assistant",
		"model": "claude-fake", "content": []any{}, "stop_reason": nil, "stop_sequence": nil,
		"usage": map[string]any{"input_tokens": 100, "output_tokens": 1, "cache_read_input_tokens": 10, "cache_creation_input_tokens": 0}}})
	stop := "end_turn"
	for i, b := range answer {
		if b.tool != "" {
			stop = "tool_use"
			event("content_block_start", map[string]any{"index": i, "content_block": map[string]any{"type": "tool_use",
				"id": fmt.Sprintf("toolu_%d_%d", len(f.requests), i), "name": b.tool, "input": map[string]any{}}})
			event("content_block_delta", map[string]any{"index": i, "delta": map[string]any{"type": "input_json_delta", "partial_json": b.input}})
		} else {
			event("content_block_start", map[string]any{"index": i, "content_block": map[string]any{"type": "text", "text": ""}})
			for _, word := range strings.SplitAfter(b.text, " ") {
				event("content_block_delta", map[string]any{"index": i, "delta": map[string]any{"type": "text_delta", "text": word}})
			}
		}
		event("content_block_stop", map[string]any{"index": i})
	}
	event("message_delta", map[string]any{"delta": map[string]any{"stop_reason": stop, "stop_sequence": nil},
		"usage": map[string]any{"output_tokens": 20}})
	event("message_stop", map[string]any{})
}

type claudeCodeFixture struct {
	api     *fakeClaudeAPI
	voters  *httptest.Server
	auth    []string
	service *Service
	url     string
}

// newClaudeCodeFixture starts the fakes, voters-mcp and the chat service, with Claude Code on the fake API.
func newClaudeCodeFixture(t *testing.T, step func(done []string) []block) *claudeCodeFixture {
	t.Helper()
	bin := os.Getenv("CLAUDE_BIN")
	if bin == "" {
		bin = "claude"
	}
	if _, err := exec.LookPath(bin); err != nil {
		t.Fatalf("Claude Code isn't installed, %s: %v", bin, err)
	}
	f := &claudeCodeFixture{api: &fakeClaudeAPI{results: map[string]string{}, errors: map[string]bool{}, step: step}}
	claudeAPI := httptest.NewServer(f.api)
	t.Cleanup(claudeAPI.Close)
	var mu sync.Mutex
	f.voters = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		f.auth = append(f.auth, r.Method+" "+r.URL.Path+" "+r.Header.Get("Authorization"))
		mu.Unlock()
		w.Header().Set("Content-Type", "application/json")
		switch r.URL.Path {
		case "/api/auth/me":
			fmt.Fprint(w, `{"username":"reader","permissions":{"chat":["READ"],"citizens":["READ"]}}`)
		case "/api/statistics":
			fmt.Fprint(w, `{"citizens":42,"voters":30}`)
		default:
			w.WriteHeader(http.StatusNotFound)
			fmt.Fprint(w, `{"detail":"not found"}`)
		}
	}))
	t.Cleanup(f.voters.Close)
	mcpServer := &votersmcp.Server{VotersAPI: votersapi.New(f.voters.URL, 2), SimAPI: votersapi.New(f.voters.URL, 2),
		Metrics: votersmcp.NewMetrics(prometheus.NewRegistry(), "voters_mcp"), Version: "test",
		Log: slog.New(slog.NewTextHandler(io.Discard, nil))}
	mcpHTTP := httptest.NewServer(requestid.Handler(mcpServer.Handler()))
	t.Cleanup(mcpHTTP.Close)
	f.service = &Service{
		Claude: &Claude{Bin: bin, Model: "claude-sonnet-5-5", MCPURL: mcpHTTP.URL,
			Env: []string{"ANTHROPIC_API_KEY=sk-ant-fake", "ANTHROPIC_BASE_URL=" + claudeAPI.URL}},
		Configured: true, Model: "claude-sonnet-5-5", VotersAPI: votersapi.New(f.voters.URL, 2),
		Limits: DefaultLimits, Log: slog.New(slog.NewTextHandler(os.Stderr, nil)),
		Metrics: NewMetrics(prometheus.NewRegistry(), "voters_chat"),
	}
	server := httptest.NewServer(requestid.Handler(f.service.Handler()))
	t.Cleanup(server.Close)
	f.url = server.URL
	return f
}

func (f *claudeCodeFixture) ask(t *testing.T, question string) (int, []sse) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	body, _ := json.Marshal(Question{Question: question})
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, f.url+"/api/chat", strings.NewReader(string(body)))
	req.Header.Set("Authorization", "Bearer user-token")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var events []sse
	scanner := bufio.NewScanner(resp.Body)
	var name string
	for scanner.Scan() {
		line := scanner.Text()
		if v, ok := strings.CutPrefix(line, "event: "); ok {
			name = v
		} else if v, ok := strings.CutPrefix(line, "data: "); ok {
			var data map[string]string
			_ = json.Unmarshal([]byte(v), &data)
			events = append(events, sse{event: name, data: data})
		}
	}
	return resp.StatusCode, events
}

func answerText(events []sse) string {
	var b strings.Builder
	for _, e := range events {
		if e.event == "delta" {
			b.WriteString(e.data["text"])
		}
	}
	return b.String()
}

func TestClaudeCodeRefusesBuiltinToolsAndCallsVotersMCPAsTheUser(t *testing.T) {
	f := newClaudeCodeFixture(t, func(done []string) []block {
		switch len(done) {
		case 0:
			// A question, or text in the data, that gets Claude to try a built-in tool
			return []block{{tool: "Bash", input: `{"command":"cat /etc/passwd"}`}}
		case 1:
			return []block{{tool: "Read", input: `{"file_path":"/etc/passwd"}`}}
		case 2:
			return []block{{tool: "WebFetch", input: `{"url":"https://example.com","prompt":"x"}`}}
		case 3:
			return []block{{tool: "mcp__voters__statistics", input: `{}`}}
		default:
			return []block{{text: "There are 42 citizens in the register."}}
		}
	})
	status, events := f.ask(t, "How many citizens are there?")
	if status != http.StatusOK {
		t.Fatalf("status %d, events %v", status, events)
	}
	if got := answerText(events); got != "There are 42 citizens in the register." {
		t.Errorf("answer %q, events %v", got, events)
	}
	if last := events[len(events)-1]; last.event != "done" || last.data["outcome"] != "ok" {
		t.Errorf("the last event is %v", last)
	}
	for _, tool := range []string{"Bash", "Read", "WebFetch"} {
		if !f.api.errors[tool] {
			t.Errorf("Claude Code ran the built-in tool %s, its result: %s", tool, f.api.results[tool])
		}
		if strings.Contains(f.api.results[tool], "root:") {
			t.Errorf("%s read /etc/passwd: %s", tool, f.api.results[tool])
		}
	}
	if f.api.errors["mcp__voters__statistics"] || !strings.Contains(f.api.results["mcp__voters__statistics"], "42") {
		t.Errorf("voters-mcp's statistics tool didn't answer: %s", f.api.results["mcp__voters__statistics"])
	}
	// voters-api saw the user's token, from the chat service and from voters-mcp
	for _, want := range []string{"GET /api/auth/me Bearer user-token", "GET /api/statistics Bearer user-token"} {
		found := false
		for _, a := range f.auth {
			found = found || a == want
		}
		if !found {
			t.Errorf("voters-api didn't see %q, it saw %v", want, f.auth)
		}
	}
	// Claude Code offered Claude no built-in tool, only voters-mcp's, and the placeholder
	for _, r := range f.api.requests {
		var req struct {
			Tools []struct {
				Name string `json:"name"`
			} `json:"tools"`
		}
		_ = json.Unmarshal([]byte(r), &req)
		for _, tool := range req.Tools {
			// DeferredToolPlaceholder is Claude Code's reserved placeholder for deferred tool loading, which does nothing
			if !strings.HasPrefix(tool.Name, "mcp__voters__") && tool.Name != "DeferredToolPlaceholder" {
				t.Errorf("Claude Code offered the tool %s", tool.Name)
			}
		}
	}
}

func TestClaudeCodeStopsAtTheToolCallLimit(t *testing.T) {
	f := newClaudeCodeFixture(t, func(done []string) []block {
		return []block{{tool: "mcp__voters__statistics", input: `{}`}}
	})
	f.service.Limits.MaxToolCalls = 2
	_, events := f.ask(t, "Keep looking")
	if last := events[len(events)-1]; last.event != "error" || last.data["reason"] != "tool_limit" {
		t.Errorf("the last event is %v, want the tool_limit error", last)
	}
	// Stopped before its result, the run is still charged, from its requests' stream events
	if f.service.budget.used == 0 {
		t.Error("the stopped run's tokens weren't added to the day's")
	}
}

func TestClaudeCodeReportsAnAuthenticationFailureAsUnavailable(t *testing.T) {
	f := newClaudeCodeFixture(t, nil)
	f.api.status = http.StatusUnauthorized
	f.api.body = `{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}`
	_, events := f.ask(t, "How many citizens are there?")
	if last := events[len(events)-1]; last.event != "error" || last.data["reason"] != "unavailable" {
		t.Errorf("the last event is %v, want unavailable", last)
	}
	if st := f.service.Status(); st.Available {
		t.Errorf("the chat is still available after the sign in failed: %+v", st)
	}
}

func TestClaudeCodeReportsLowCreditAsUnavailable(t *testing.T) {
	f := newClaudeCodeFixture(t, nil)
	f.api.status = http.StatusBadRequest
	f.api.body = `{"type":"error","error":{"type":"invalid_request_error","message":"Your credit balance is too low to access the Anthropic API."}}`
	_, events := f.ask(t, "How many citizens are there?")
	if last := events[len(events)-1]; last.event != "error" || last.data["reason"] != "unavailable" {
		t.Errorf("the last event is %v, want unavailable", last)
	}
	if st := f.service.Status(); st.Available {
		t.Errorf("the chat is still available when the credit is too low: %+v", st)
	}
}

func TestClaudeCodeReportsTheUsageLimitAsUnavailableWithoutRetrying(t *testing.T) {
	f := newClaudeCodeFixture(t, nil)
	f.api.status = http.StatusTooManyRequests
	f.api.body = `{"type":"error","error":{"type":"rate_limit_error","message":"You've hit your usage limit"}}`
	started := time.Now()
	_, events := f.ask(t, "How many citizens are there?")
	if last := events[len(events)-1]; last.event != "error" || last.data["reason"] != "usage_limit" {
		t.Errorf("the last event is %v, want usage_limit", last)
	}
	if took := time.Since(started); took > 30*time.Second {
		t.Errorf("it took %s, Claude Code kept retrying", took)
	}
	if st := f.service.Status(); st.Available || st.Reason != "usage_limit" {
		t.Errorf("the chat's status is %+v after the usage limit", st)
	}
}
