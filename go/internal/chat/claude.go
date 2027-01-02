package chat

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
)

// MCPServerName is the name Claude Code gives voters-mcp, so its tools are mcp__voters__<tool>, the only tools it may
// use, see AllowedTools.
const MCPServerName = "voters"

// AllowedTools is Claude Code's --allowedTools: voters-mcp's tools, and nothing else.
const AllowedTools = "mcp__" + MCPServerName + "__*"

// BuiltinTools are Claude Code's built-in tools, named again in --disallowedTools, though --tools "" already leaves
// them out, so a future version that adds one to the empty set still can't run commands, read files or fetch pages.
var BuiltinTools = []string{"Agent", "Bash", "BashOutput", "Edit", "ExitPlanMode", "Glob", "Grep", "KillShell",
	"LS", "MultiEdit", "NotebookEdit", "NotebookRead", "PowerShell", "Read", "Skill", "SlashCommand", "Task",
	"TodoWrite", "WebFetch", "WebSearch", "Write"}

// Claude runs Claude Code, headless, for one question.
type Claude struct {
	// Bin is the claude executable
	Bin string
	// Model is --model, e.g. claude-sonnet-5-5, and Effort --effort, e.g. low, none if empty
	Model, Effort string
	// MCPURL is voters-mcp's streamable HTTP endpoint, e.g. http://voters-mcp:8080/mcp
	MCPURL string
	// Env is the credential and any other variables Claude Code gets, e.g. CLAUDE_CODE_OAUTH_TOKEN=…, it inherits none
	// of the service's environment
	Env []string
	// TempDir is where each run's empty home and working directories are made, the system's if empty
	TempDir string
}

// Run is one question's run: what Claude Code said and did.
type Run struct {
	// Prompt is the question, with the conversation so far, sent on Claude Code's standard input
	Prompt string
	// System is the system prompt
	System string
	// Token is the user's voters-api token, which Claude Code sends voters-mcp
	Token string
	// Correlation is the request's correlation id, sent to voters-mcp
	Correlation string
}

// Event is what Claude Code did, as it streams its answer.
type Event struct {
	// Text is a piece of the answer
	Text string
	// Tool is the name of a tool Claude called, without its arguments
	Tool string
}

// Result is how a run ended.
type Result struct {
	Usage Usage
	// ToolCalls are the tools Claude called
	ToolCalls int
	// Denied are the tool calls Claude Code refused, e.g. a built-in tool
	Denied int
	// Refused is whether Claude declined to answer, the refusal stop reason
	Refused bool
	// Error is Claude Code's error: the API's, e.g. authentication_failed or rate_limit, or "", and ErrorText its
	// message
	Error, ErrorText string
	// Text is the whole answer, from Claude Code's result
	Text string
}

// Usage is the tokens a run used.
type Usage struct {
	Input, Output, CacheRead, CacheCreation int64
}

// Total is all the tokens.
func (u Usage) Total() int64 {
	return u.Input + u.Output + u.CacheRead + u.CacheCreation
}

// ErrStopped is returned when the callback stopped the run, e.g. for too many tool calls.
var ErrStopped = errors.New("the run was stopped")

// mcpConfig is Claude Code's --mcp-config: voters-mcp, with the user's token.
func (c *Claude) mcpConfig(r Run) ([]byte, error) {
	headers := map[string]string{"Authorization": "Bearer " + r.Token}
	if r.Correlation != "" {
		headers["X-Correlation-ID"] = r.Correlation
	}
	return json.Marshal(map[string]any{"mcpServers": map[string]any{
		MCPServerName: map[string]any{"type": "http", "url": c.MCPURL, "headers": headers},
	}})
}

// Args are Claude Code's arguments: print mode, streaming JSON, only voters-mcp's tools, no built-in tool, no settings,
// memory, session or slash command.
func (c *Claude) Args(mcpConfigFile, system string) []string {
	args := []string{"-p", "--output-format", "stream-json", "--verbose", "--include-partial-messages",
		"--tools", "", "--restricted",
		"--strict-mcp-config", "--mcp-config", mcpConfigFile,
		"--allowedTools", AllowedTools,
		"--disallowedTools", strings.Join(BuiltinTools, ","),
		"--permission-mode", "dontAsk",
		"--setting-sources", "",
		"--no-session-persistence", "--disable-slash-commands",
		"--system-prompt", system}
	if c.Model != "" {
		args = append(args, "--model", c.Model)
	}
	if c.Effort != "" {
		args = append(args, "--effort", c.Effort)
	}
	return args
}

// Execute runs Claude Code for r, calling each with what it does. If each returns false, Claude Code is stopped, and
// Execute returns ErrStopped with what it had done. The run has an empty home and working directory of its own, removed
// when it ends, and voters-mcp's token is in a file only it can read.
func (c *Claude) Execute(ctx context.Context, r Run, each func(Event) bool) (Result, error) {
	dir, err := os.MkdirTemp(c.TempDir, "chat-")
	if err != nil {
		return Result{}, err
	}
	defer os.RemoveAll(dir)
	home, work := filepath.Join(dir, "home"), filepath.Join(dir, "work")
	for _, d := range []string{home, work} {
		if err := os.Mkdir(d, 0o700); err != nil {
			return Result{}, err
		}
	}
	config, err := c.mcpConfig(r)
	if err != nil {
		return Result{}, err
	}
	configFile := filepath.Join(dir, "mcp.json")
	if err := os.WriteFile(configFile, config, 0o600); err != nil {
		return Result{}, err
	}

	cmd := exec.CommandContext(ctx, c.Bin, c.Args(configFile, r.System)...)
	cmd.Dir = work
	cmd.Env = append([]string{
		"HOME=" + home, "CLAUDE_CONFIG_DIR=" + filepath.Join(home, ".claude"), "TMPDIR=" + dir,
		"PATH=/usr/local/bin:/usr/bin:/bin",
		"DISABLE_AUTOUPDATER=1", "DISABLE_TELEMETRY=1", "DISABLE_ERROR_REPORTING=1",
		"CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC=1", "CLAUDE_CODE_DISABLE_AUTO_MEMORY=1",
		fmt.Sprintf("CLAUDE_CODE_MAX_RETRIES=%d", maxRetries),
	}, c.Env...)
	cmd.Stdin = strings.NewReader(r.Prompt)
	// Its own process group, so stopping it stops anything it started
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	cmd.Cancel = func() error { return syscall.Kill(-cmd.Process.Pid, syscall.SIGKILL) }
	cmd.WaitDelay = 5 * time.Second
	// Its standard error is discarded, as it may hold the question
	cmd.Stderr = nil
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return Result{}, err
	}
	if err := cmd.Start(); err != nil {
		return Result{}, fmt.Errorf("starting Claude Code: %w", err)
	}
	res, stopped := parse(stdout, each)
	if stopped {
		// Stopped by each, or for an API error, see parse
		_ = cmd.Cancel()
	}
	_, _ = io.Copy(io.Discard, stdout)
	waitErr := cmd.Wait()
	switch {
	case stopped && res.Error == "":
		return res, ErrStopped
	case stopped:
		return res, nil
	case ctx.Err() != nil:
		return res, ctx.Err()
	case waitErr != nil && res.Error == "" && !res.Refused:
		// Claude Code's stderr may hold the question, only its exit status is returned
		return res, fmt.Errorf("Claude Code failed: %w", waitErr)
	}
	return res, nil
}

// message is the part of Claude Code's stream-json lines that matters here.
type message struct {
	Type    string `json:"type"`
	Subtype string `json:"subtype"`
	// An api_retry's attempt and HTTP status
	Attempt     int `json:"attempt"`
	ErrorStatus int `json:"error_status"`
	Event       *struct {
		Type  string `json:"type"`
		Delta *struct {
			Type string `json:"type"`
			Text string `json:"text"`
		} `json:"delta"`
		// message_start's message has the request's input tokens, message_delta's usage its output tokens so far
		Message *struct {
			Usage *apiUsage `json:"usage"`
		} `json:"message"`
		Usage *apiUsage `json:"usage"`
	} `json:"event"`
	Message *struct {
		StopReason string `json:"stop_reason"`
		Content    []struct {
			Type string `json:"type"`
			Name string `json:"name"`
			Text string `json:"text"`
		} `json:"content"`
	} `json:"message"`
	// An assistant message that is an API error has error, e.g. authentication_failed, rate_limit or billing_error
	Error    string `json:"error"`
	APIError any    `json:"api_error"`
	// The result's
	IsError           bool      `json:"is_error"`
	Result            string    `json:"result"`
	StopReason        string    `json:"stop_reason"`
	TerminalReason    string    `json:"terminal_reason"`
	PermissionDenials []any     `json:"permission_denials"`
	Usage             *apiUsage `json:"usage"`
}

// apiUsage is the API's and Claude Code's token counts.
type apiUsage struct {
	Input         int64 `json:"input_tokens"`
	Output        int64 `json:"output_tokens"`
	CacheRead     int64 `json:"cache_read_input_tokens"`
	CacheCreation int64 `json:"cache_creation_input_tokens"`
}

// streamUsage adds up the tokens of a run's requests from their stream events as they come, so a run that is stopped
// before its result, which has the total, is still charged: each message_start's input tokens, and the output tokens
// of its last message_delta, which counts them so far.
type streamUsage struct {
	done    Usage
	pending int64
}

func (u *streamUsage) start(a *apiUsage) {
	u.done.Output += u.pending
	u.done.Input += a.Input
	u.done.CacheRead += a.CacheRead
	u.done.CacheCreation += a.CacheCreation
	u.pending = a.Output
}

func (u *streamUsage) delta(a *apiUsage) {
	u.pending = max(u.pending, a.Output)
}

func (u *streamUsage) total() Usage {
	t := u.done
	t.Output += u.pending
	return t
}

// maxRetries is how many times Claude Code may retry a request that failed for another reason, e.g. the API was
// overloaded, before it's stopped.
const maxRetries = 3

// fatalError is whether a failed request's error, or HTTP status, won't be better if it's retried: a failed sign in,
// the API's credit or the usage limit.
func fatalError(err string, status int) bool {
	switch err {
	case "authentication_failed", "billing_error", "rate_limit", "no_credential":
		return true
	}
	return status == 401 || status == 402 || status == 403 || status == 429
}

// parse reads Claude Code's stream-json output, calling each with the answer's text as it streams and each tool Claude
// calls, until the result, or until each returns false, or a request fails and shouldn't be retried, see fatalError,
// when it returns stopped, with the request's error in Error.
func parse(r io.Reader, each func(Event) bool) (res Result, stopped bool) {
	scanner := bufio.NewScanner(r)
	scanner.Buffer(make([]byte, 64*1024), 8*1024*1024)
	streamed := false
	var usage streamUsage
	// The result's usage is the total, without it, e.g. when the run is stopped, the stream events' sum
	haveResult := false
	defer func() {
		if !haveResult {
			res.Usage = usage.total()
		}
	}()
	for scanner.Scan() {
		var m message
		if json.Unmarshal(scanner.Bytes(), &m) != nil {
			continue
		}
		switch m.Type {
		case "system":
			// Claude Code retries a failed request, up to ten times with backoff. A failed sign in, the API's credit
			// and the usage limit won't be better next time, so it's stopped at once, any other error after a few
			if m.Subtype == "api_retry" {
				if fatalError(m.Error, m.ErrorStatus) || m.Attempt >= maxRetries {
					res.Error = m.Error
					if res.Error == "" {
						res.Error = fmt.Sprintf("http_%d", m.ErrorStatus)
					}
					return res, true
				}
			}
		case "stream_event":
			if m.Event != nil && m.Event.Type == "message_start" && m.Event.Message != nil && m.Event.Message.Usage != nil {
				usage.start(m.Event.Message.Usage)
			}
			if m.Event != nil && m.Event.Type == "message_delta" && m.Event.Usage != nil {
				usage.delta(m.Event.Usage)
			}
			if m.Event != nil && m.Event.Type == "content_block_delta" && m.Event.Delta != nil && m.Event.Delta.Type == "text_delta" && m.Event.Delta.Text != "" {
				streamed = true
				if !each(Event{Text: m.Event.Delta.Text}) {
					return res, true
				}
			}
		case "assistant":
			if m.Message == nil {
				continue
			}
			if m.Error != "" {
				res.Error = m.Error
				for _, c := range m.Message.Content {
					if c.Type == "text" {
						res.ErrorText = c.Text
					}
				}
				continue
			}
			if m.Message.StopReason == "refusal" {
				res.Refused = true
			}
			for _, c := range m.Message.Content {
				if c.Type == "tool_use" {
					res.ToolCalls++
					if !each(Event{Tool: strings.TrimPrefix(c.Name, "mcp__"+MCPServerName+"__")}) {
						return res, true
					}
				}
			}
		case "result":
			if m.Usage != nil {
				haveResult = true
				res.Usage = Usage{Input: m.Usage.Input, Output: m.Usage.Output, CacheRead: m.Usage.CacheRead, CacheCreation: m.Usage.CacheCreation}
			}
			res.Denied = len(m.PermissionDenials)
			if m.StopReason == "refusal" {
				res.Refused = true
			}
			if m.IsError && res.Error == "" {
				res.Error = "error"
				if s, ok := m.APIError.(string); ok && s != "" {
					res.Error = s
				}
				res.ErrorText = m.Result
			}
			if !m.IsError {
				res.Text = m.Result
				// Without partial messages the answer only comes in the result
				if !streamed && m.Result != "" && !res.Refused {
					each(Event{Text: m.Result})
				}
			}
		}
	}
	return res, false
}
