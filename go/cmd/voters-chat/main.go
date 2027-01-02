// voters-chat is the chat service, see internal/chat: users ask questions about the voter register and the simulation
// in the voters and simulator web UIs, and Claude answers them with voters-mcp's tools, as the user. It serves
// GET /api/chat/status and POST /api/chat, which the voters Ingress routes to it, and /healthz, /readyz and /metrics,
// on --listen. It runs Claude Code, claude, headless for each question, on CLAUDE_CODE_OAUTH_TOKEN, the Claude
// subscription's token, or ANTHROPIC_API_KEY. With neither, the chat is unavailable, and the UIs hide it.
package main

import (
	"context"
	"errors"
	"flag"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/chat"
	"github.com/pc-dae-voters/voters/go/internal/health"
	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
)

var version = "dev"

func main() {
	d := chat.DefaultLimits
	listen := flag.String("listen", ":8080", "address for /api/chat, /healthz, /readyz and /metrics")
	votersAPI := flag.String("voters-api", envOr("VOTERS_API_URL", "http://voters-api:8080"), "voters-api's URL, VOTERS_API_URL, to check the user may chat")
	mcpURL := flag.String("mcp", envOr("VOTERS_MCP_URL", "http://voters-mcp:8080/mcp"), "voters-mcp's endpoint, VOTERS_MCP_URL")
	claudeBin := flag.String("claude", envOr("CLAUDE_BIN", "claude"), "the Claude Code executable, CLAUDE_BIN")
	model := flag.String("model", envOr("CHAT_MODEL", "claude-sonnet-5-5"), "the model Claude Code uses, CHAT_MODEL")
	effort := flag.String("effort", envOr("CHAT_EFFORT", "low"), "Claude Code's effort, CHAT_EFFORT, none if empty")
	perUser := flag.Int("per-user-per-hour", envInt("CHAT_PER_USER_PER_HOUR", d.PerUserPerHour), "the most questions a user may ask in an hour, CHAT_PER_USER_PER_HOUR")
	dailyTokens := flag.Int64("daily-tokens", int64(envInt("CHAT_DAILY_TOKENS", int(d.DailyTokens))), "the most tokens the service may use in a day, CHAT_DAILY_TOKENS")
	toolCalls := flag.Int("max-tool-calls", envInt("CHAT_MAX_TOOL_CALLS", d.MaxToolCalls), "the most tool calls for one question, CHAT_MAX_TOOL_CALLS")
	concurrent := flag.Int("concurrent", envInt("CHAT_CONCURRENT", d.Concurrent), "the most questions answered at once, CHAT_CONCURRENT")
	flag.Parse()
	log := slog.New(requestid.LogHandler(slog.NewJSONHandler(os.Stdout, nil)))

	limits := d
	limits.PerUserPerHour, limits.DailyTokens, limits.MaxToolCalls, limits.Concurrent = *perUser, *dailyTokens, *toolCalls, *concurrent
	// Claude Code gets only its credential, and where the API is for tests, none of the service's other variables
	var env []string
	for _, name := range []string{"CLAUDE_CODE_OAUTH_TOKEN", "ANTHROPIC_API_KEY", "ANTHROPIC_BASE_URL"} {
		if v := os.Getenv(name); v != "" {
			env = append(env, name+"="+v)
		}
	}
	configured := os.Getenv("CLAUDE_CODE_OAUTH_TOKEN") != "" || os.Getenv("ANTHROPIC_API_KEY") != ""
	s := &chat.Service{
		Claude:     &chat.Claude{Bin: *claudeBin, Model: *model, Effort: *effort, MCPURL: *mcpURL, Env: env},
		Configured: configured,
		Model:      *model,
		VotersAPI:  votersapi.New(*votersAPI, 8),
		Limits:     limits,
		Log:        log,
	}
	if err := run(*listen, s, log); err != nil {
		log.Error("voters-chat stopped", "error", err)
		os.Exit(1)
	}
}

func envOr(name, def string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return def
}

func envInt(name string, def int) int {
	if v, err := strconv.Atoi(os.Getenv(name)); err == nil && v > 0 {
		return v
	}
	return def
}

func run(listen string, s *chat.Service, log *slog.Logger) error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	shutdownTracing, err := tracing.Start(ctx, "voters-chat", version, log)
	if err != nil {
		return err
	}
	defer shutdownTracing(context.Background())

	// There's no main loop, the server is alive while it serves, so the probes only fail if the process hangs
	status := health.New("voters_chat", time.Minute)
	s.Metrics = chat.NewMetrics(status.Registry(), status.Prefix())
	go func() {
		ticker := time.NewTicker(10 * time.Second)
		defer ticker.Stop()
		for {
			status.Tick()
			s.Status()
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
			}
		}
	}()

	mux := http.NewServeMux()
	api := tracing.Handler(requestid.Handler(s.Handler()))
	mux.Handle("/api/chat", api)
	mux.Handle("/api/chat/", api)
	mux.Handle("/", status.Handler())
	server := &http.Server{Addr: listen, Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()
	if s.Configured {
		log.Info("voters-chat started", "version", version, "listen", listen, "model", s.Model)
	} else {
		log.Warn("voters-chat started without CLAUDE_CODE_OAUTH_TOKEN or ANTHROPIC_API_KEY, the chat is unavailable", "version", version, "listen", listen)
	}
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	log.Info("voters-chat stopped")
	return nil
}
