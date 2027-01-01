// voters-mcp is a read-only MCP server over voters-api and sim-api, see internal/votersmcp: it serves MCP's streamable
// HTTP transport on /mcp, and /healthz, /readyz and /metrics, on --listen. Each MCP request must carry the caller's
// voters-api bearer token, which it passes on, it has no credentials of its own. In the cluster it's reached through
// its ClusterIP Service, e.g. by the chat service, or from a laptop with kubectl port-forward, see go/README.md.
package main

import (
	"context"
	"errors"
	"flag"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/health"
	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
	"github.com/pc-dae-voters/voters/go/internal/votersmcp"
)

var version = "dev"

func main() {
	listen := flag.String("listen", ":8080", "address for /mcp, /healthz, /readyz and /metrics")
	votersAPI := flag.String("voters-api", envOr("VOTERS_API_URL", "http://voters-api:8080"), "voters-api's URL, VOTERS_API_URL")
	simAPI := flag.String("sim-api", envOr("SIM_API_URL", "http://sim-api:8080"), "sim-api's URL, SIM_API_URL")
	flag.Parse()
	log := slog.New(requestid.LogHandler(slog.NewJSONHandler(os.Stdout, nil)))
	if err := run(*listen, *votersAPI, *simAPI, log); err != nil {
		log.Error("voters-mcp stopped", "error", err)
		os.Exit(1)
	}
}

func envOr(name, def string) string {
	if v := os.Getenv(name); v != "" {
		return v
	}
	return def
}

func run(listen, votersAPI, simAPI string, log *slog.Logger) error {
	ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	shutdownTracing, err := tracing.Start(ctx, "voters-mcp", version, log)
	if err != nil {
		return err
	}
	defer shutdownTracing(context.Background())

	// There's no main loop, the server is alive while it serves, so the probes only fail if the process hangs
	status := health.New("voters_mcp", time.Minute)
	go func() {
		ticker := time.NewTicker(10 * time.Second)
		defer ticker.Stop()
		for {
			status.Tick()
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
			}
		}
	}()

	s := &votersmcp.Server{
		VotersAPI: votersapi.New(votersAPI, 16),
		SimAPI:    votersapi.New(simAPI, 8),
		Log:       log,
		Metrics:   votersmcp.NewMetrics(status.Registry(), status.Prefix()),
		Version:   version,
	}
	mux := http.NewServeMux()
	mux.Handle("/mcp", tracing.Handler(requestid.Handler(s.Handler())))
	mux.Handle("/", status.Handler())
	server := &http.Server{Addr: listen, Handler: mux, ReadHeaderTimeout: 5 * time.Second}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()
	log.Info("voters-mcp started", "version", version, "listen", listen, "votersApi", votersAPI, "simApi", simAPI)
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	log.Info("voters-mcp stopped")
	return nil
}
