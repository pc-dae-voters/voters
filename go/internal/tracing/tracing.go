// Package tracing sends the programs' traces to an OpenTelemetry collector with OTLP over HTTP, e.g. the cluster's otel
// gateway, which sends them on to Tempo and New Relic. It is off unless TRACING_ENABLED is true, and is configured by
// the standard OpenTelemetry environment variables:
//
//	OTEL_EXPORTER_OTLP_ENDPOINT   the collector, e.g. http://gateway-collector.otel.svc:4318, the SDK adds /v1/traces
//	OTEL_TRACES_SAMPLER_ARG       the share of the traces the program starts that are kept, default 0.1, DefaultRatio,
//	                              as there are thousands of ticks, daily tasks and ballots an hour. A trace a caller
//	                              started keeps the caller's decision
//	OTEL_TRACES_SAMPLER           the SDK's sampler instead, e.g. always_on
//	OTEL_SERVICE_NAME             overrides the service name the program gives
//	OTEL_RESOURCE_ATTRIBUTES      more attributes for every span, e.g. deployment.environment.name=kind
//
// The programs always propagate W3C trace context, so a call from a traced sim-api request to sim-manager, or from a
// sim-worker to voters-api, continues the caller's trace. Database queries are spans only inside a span that is being
// recorded, see QueryTracer, so the idle loops' polling makes no traces.
package tracing

import (
	"context"
	"log/slog"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"go.opentelemetry.io/contrib/instrumentation/net/http/otelhttp"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/exporters/otlp/otlptrace/otlptracehttp"
	"go.opentelemetry.io/otel/propagation"
	"go.opentelemetry.io/otel/sdk/resource"
	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/trace"
)

// scope is the instrumentation scope of the programs' own spans.
const scope = "github.com/pc-dae-voters/voters/go"

// Enabled is whether TRACING_ENABLED is true.
func Enabled() bool {
	on, _ := strconv.ParseBool(os.Getenv("TRACING_ENABLED"))
	return on
}

// Start sets up the propagation of trace context and, if Enabled, the export of the program's spans, named service,
// with its version. Call the function it returns before the program exits, it sends the spans not yet sent, waiting
// for up to 5 seconds.
func Start(ctx context.Context, service, version string, log *slog.Logger) (shutdown func(context.Context) error, err error) {
	otel.SetTextMapPropagator(propagation.NewCompositeTextMapPropagator(propagation.TraceContext{}, propagation.Baggage{}))
	if !Enabled() {
		return func(context.Context) error { return nil }, nil
	}
	exporter, err := otlptracehttp.New(ctx)
	if err != nil {
		return nil, err
	}
	// No schema URL, so the attributes from the environment always merge with the program's
	res, err := resource.New(ctx, resource.WithTelemetrySDK(),
		resource.WithAttributes(attribute.String("service.name", service), attribute.String("service.version", version)),
		resource.WithFromEnv())
	if err != nil {
		return nil, err
	}
	options := []sdktrace.TracerProviderOption{sdktrace.WithBatcher(exporter), sdktrace.WithResource(res)}
	if os.Getenv("OTEL_TRACES_SAMPLER") == "" {
		options = append(options, sdktrace.WithSampler(Sampler()))
	}
	provider := sdktrace.NewTracerProvider(options...)
	otel.SetTracerProvider(provider)
	otel.SetErrorHandler(&errorLog{log: log, every: time.Minute})
	log.Info("sending traces", "service", service)
	return func(ctx context.Context) error {
		ctx, cancel := context.WithTimeout(ctx, 5*time.Second)
		defer cancel()
		return provider.Shutdown(ctx)
	}, nil
}

// DefaultRatio is the share of the traces a program starts that are kept, unless OTEL_TRACES_SAMPLER_ARG says.
const DefaultRatio = 0.1

// Sampler keeps a caller's decision, and OTEL_TRACES_SAMPLER_ARG's share, or DefaultRatio, of the traces the program
// starts.
func Sampler() sdktrace.Sampler {
	ratio, err := strconv.ParseFloat(strings.TrimSpace(os.Getenv("OTEL_TRACES_SAMPLER_ARG")), 64)
	if err != nil || ratio < 0 || ratio > 1 {
		ratio = DefaultRatio
	}
	return sdktrace.ParentBased(sdktrace.TraceIDRatioBased(ratio))
}

// errorLog logs the SDK's errors, e.g. that the collector can't be reached, at most once every period, as the exporter
// fails every few seconds while the collector is down.
type errorLog struct {
	log   *slog.Logger
	every time.Duration
	mu    sync.Mutex
	last  time.Time
}

func (e *errorLog) Handle(err error) {
	e.mu.Lock()
	defer e.mu.Unlock()
	if time.Since(e.last) < e.every {
		return
	}
	e.last = time.Now()
	e.log.Warn("tracing", "error", err)
}

// Tracer is the programs' tracer, from the provider Start set.
func Tracer() trace.Tracer {
	return otel.Tracer(scope)
}

// untraced are the paths that are never traced: the probes and the metrics, which are called every few seconds.
var untraced = map[string]bool{"/healthz": true, "/readyz": true, "/metrics": true}

// Handler traces the requests h serves, apart from the probes' and the metrics', continuing the caller's trace. A
// span is named after the method and, for sim-manager's internal API, whose paths have no ids, the path, so the span
// names, which Tempo's span metrics use as a label, have only a few values.
func Handler(h http.Handler) http.Handler {
	return otelhttp.NewHandler(h, "http",
		otelhttp.WithFilter(func(r *http.Request) bool { return !untraced[r.URL.Path] }),
		otelhttp.WithSpanNameFormatter(SpanName))
}

// SpanName is a request's span's name: the method, followed by the path for sim-manager's internal API.
func SpanName(_ string, r *http.Request) string {
	if strings.HasPrefix(r.URL.Path, "/internal/") && !strings.ContainsAny(r.URL.Path[len("/internal/"):], "/") {
		return r.Method + " " + r.URL.Path
	}
	return r.Method
}

// Transport traces the requests made through base, passing on the trace context, e.g. to voters-api. The client spans
// are named after the method, their url.full attribute has the path, which can have ids, e.g. a citizen's.
func Transport(base http.RoundTripper) http.RoundTripper {
	return otelhttp.NewTransport(base)
}
