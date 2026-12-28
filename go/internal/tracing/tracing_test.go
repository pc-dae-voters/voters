package tracing

import (
	"context"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"go.opentelemetry.io/otel"
	"go.opentelemetry.io/otel/codes"
	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/sdk/trace/tracetest"
	"go.opentelemetry.io/otel/trace"
	"go.opentelemetry.io/otel/trace/noop"
	collectortrace "go.opentelemetry.io/proto/otlp/collector/trace/v1"
	"google.golang.org/protobuf/proto"
)

// record makes the global provider one that records the spans, for the test.
func record(t *testing.T) *tracetest.SpanRecorder {
	t.Helper()
	t.Setenv("TRACING_ENABLED", "")
	recorder := tracetest.NewSpanRecorder()
	provider := sdktrace.NewTracerProvider(sdktrace.WithSpanProcessor(recorder))
	previous := otel.GetTracerProvider()
	otel.SetTracerProvider(provider)
	t.Cleanup(func() { otel.SetTracerProvider(previous) })
	return recorder
}

func discard() *slog.Logger { return slog.New(slog.DiscardHandler) }

func TestStartDisabled(t *testing.T) {
	t.Setenv("TRACING_ENABLED", "")
	otel.SetTracerProvider(noop.NewTracerProvider())
	shutdown, err := Start(context.Background(), "test", "1.0.0", discard())
	if err != nil {
		t.Fatal(err)
	}
	defer shutdown(context.Background())
	if _, span := Tracer().Start(context.Background(), "x"); span.IsRecording() {
		t.Error("tracing is off but spans are recorded")
	}
}

// TestStartExports sends a span to a stand-in collector, as the programs do to the otel gateway.
func TestStartExports(t *testing.T) {
	var mu sync.Mutex
	var got []*collectortrace.ExportTraceServiceRequest
	var paths []string
	collector := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		req := &collectortrace.ExportTraceServiceRequest{}
		if err := proto.Unmarshal(body, req); err != nil {
			t.Errorf("not an OTLP request: %v", err)
		}
		mu.Lock()
		got = append(got, req)
		paths = append(paths, r.URL.Path)
		mu.Unlock()
		w.Header().Set("Content-Type", "application/x-protobuf")
		w.WriteHeader(http.StatusOK)
	}))
	defer collector.Close()
	t.Setenv("TRACING_ENABLED", "true")
	t.Setenv("OTEL_EXPORTER_OTLP_ENDPOINT", collector.URL)
	t.Setenv("OTEL_RESOURCE_ATTRIBUTES", "deployment.environment.name=test")
	t.Setenv("OTEL_TRACES_SAMPLER_ARG", "1")
	previous := otel.GetTracerProvider()
	defer otel.SetTracerProvider(previous)

	shutdown, err := Start(context.Background(), "election-manager", "1.2.0", discard())
	if err != nil {
		t.Fatal(err)
	}
	_, span := Tracer().Start(context.Background(), "election-manager tick")
	traceID := span.SpanContext().TraceID()
	span.End()
	if err := shutdown(context.Background()); err != nil {
		t.Fatal(err)
	}

	mu.Lock()
	defer mu.Unlock()
	if len(got) == 0 {
		t.Fatal("the collector got no spans")
	}
	if paths[0] != "/v1/traces" {
		t.Errorf("sent to %s, want /v1/traces", paths[0])
	}
	rs := got[0].ResourceSpans[0]
	attrs := map[string]string{}
	for _, kv := range rs.Resource.Attributes {
		attrs[kv.Key] = kv.Value.GetStringValue()
	}
	if attrs["service.name"] != "election-manager" || attrs["service.version"] != "1.2.0" ||
		attrs["deployment.environment.name"] != "test" {
		t.Errorf("resource attributes %v", attrs)
	}
	s := rs.ScopeSpans[0].Spans[0]
	if s.Name != "election-manager tick" || trace.TraceID(s.TraceId) != traceID {
		t.Errorf("span %q, trace %x, want election-manager tick, %s", s.Name, s.TraceId, traceID)
	}
}

func TestStartServiceNameFromEnvironment(t *testing.T) {
	recorderless := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {}))
	defer recorderless.Close()
	t.Setenv("TRACING_ENABLED", "1")
	t.Setenv("OTEL_EXPORTER_OTLP_ENDPOINT", recorderless.URL)
	t.Setenv("OTEL_SERVICE_NAME", "renamed")
	t.Setenv("OTEL_TRACES_SAMPLER_ARG", "1")
	previous := otel.GetTracerProvider()
	defer otel.SetTracerProvider(previous)
	shutdown, err := Start(context.Background(), "sim-worker", "1.2.0", discard())
	if err != nil {
		t.Fatal(err)
	}
	defer shutdown(context.Background())
	_, span := Tracer().Start(context.Background(), "x")
	defer span.End()
	ro, ok := span.(sdktrace.ReadOnlySpan)
	if !ok {
		t.Fatalf("span %T isn't the SDK's", span)
	}
	name := ""
	for _, kv := range ro.Resource().Attributes() {
		if kv.Key == "service.name" {
			name = kv.Value.AsString()
		}
	}
	if name != "renamed" {
		t.Errorf("service.name %q, want OTEL_SERVICE_NAME's", name)
	}
}

func TestErrorLogOncePerPeriod(t *testing.T) {
	var lines int
	log := slog.New(slog.NewTextHandler(writerFunc(func(p []byte) (int, error) { lines++; return len(p), nil }), nil))
	e := &errorLog{log: log, every: 1 << 62}
	e.Handle(errors.New("collector unreachable"))
	e.Handle(errors.New("collector unreachable"))
	if lines != 1 {
		t.Errorf("logged %d times, want once", lines)
	}
}

type writerFunc func([]byte) (int, error)

func (f writerFunc) Write(p []byte) (int, error) { return f(p) }

// TestHandler checks a request continues the caller's trace, and the probes and metrics aren't traced.
func TestHandler(t *testing.T) {
	recorder := record(t)
	if _, err := Start(context.Background(), "sim-manager", "test", discard()); err != nil {
		t.Fatal(err)
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(http.StatusNoContent) })
	h := Handler(mux)
	for _, path := range []string{"/healthz", "/readyz", "/metrics"} {
		h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, path, nil))
	}
	if n := len(recorder.Ended()); n != 0 {
		t.Fatalf("the probes and metrics made %d spans", n)
	}
	req := httptest.NewRequest(http.MethodPost, "/internal/reload", nil)
	req.Header.Set("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
	h.ServeHTTP(httptest.NewRecorder(), req)
	spans := recorder.Ended()
	if len(spans) != 1 {
		t.Fatalf("%d spans, want 1", len(spans))
	}
	s := spans[0]
	if s.Name() != "POST /internal/reload" || s.SpanKind() != trace.SpanKindServer {
		t.Errorf("span %q, kind %v", s.Name(), s.SpanKind())
	}
	if s.SpanContext().TraceID().String() != "4bf92f3577b34da6a3ce929d0e0e4736" {
		t.Errorf("trace %s, want the caller's", s.SpanContext().TraceID())
	}
}

func TestSpanName(t *testing.T) {
	for path, want := range map[string]string{
		"/internal/status":   "GET /internal/status",
		"/internal/a/b":      "GET",
		"/api/citizens/1234": "GET",
		"/wp-login.php":      "GET",
	} {
		if got := SpanName("", httptest.NewRequest(http.MethodGet, path, nil)); got != want {
			t.Errorf("%s: %q, want %q", path, got, want)
		}
	}
}

// TestTransport checks a call passes on the trace context, so voters-api's spans join the caller's trace.
func TestTransport(t *testing.T) {
	recorder := record(t)
	if _, err := Start(context.Background(), "sim-worker", "test", discard()); err != nil {
		t.Fatal(err)
	}
	var traceparent string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		traceparent = r.Header.Get("traceparent")
	}))
	defer srv.Close()
	ctx, parent := Tracer().Start(context.Background(), "daily task")
	client := &http.Client{Transport: Transport(http.DefaultTransport)}
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, srv.URL+"/api/citizens/1", nil)
	resp, err := client.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	parent.End()
	want := parent.SpanContext().TraceID().String()
	if len(traceparent) < 35 || traceparent[3:35] != want {
		t.Errorf("traceparent %q, want trace %s", traceparent, want)
	}
	for _, s := range recorder.Ended() {
		if s.SpanKind() == trace.SpanKindClient && s.Name() != "GET" && s.Name() != "HTTP GET" {
			t.Errorf("client span %q has more than the method, the path can have ids", s.Name())
		}
	}
}

func TestQueryTracer(t *testing.T) {
	recorder := record(t)
	var q QueryTracer

	// Outside a recorded span, e.g. an idle worker's polling, nothing
	ctx := q.TraceQueryStart(context.Background(), nil, pgx.TraceQueryStartData{SQL: "SELECT 1"})
	q.TraceQueryEnd(ctx, nil, pgx.TraceQueryEndData{})
	if n := len(recorder.Ended()); n != 0 {
		t.Fatalf("%d spans outside a recorded span", n)
	}

	parentCtx, parent := Tracer().Start(context.Background(), "daily task")
	ctx = q.TraceQueryStart(parentCtx, nil, pgx.TraceQueryStartData{SQL: "\n  UPDATE sim_tasks SET status = $2 WHERE id = $1",
		Args: []any{1, "secret"}})
	q.TraceQueryEnd(ctx, nil, pgx.TraceQueryEndData{CommandTag: pgconn.NewCommandTag("UPDATE 3")})
	ctx = q.TraceQueryStart(parentCtx, nil, pgx.TraceQueryStartData{SQL: "SELECT nope"})
	q.TraceQueryEnd(ctx, nil, pgx.TraceQueryEndData{Err: errors.New("column nope doesn't exist")})
	if !parent.IsRecording() {
		t.Error("a query ended its parent's span")
	}
	parent.End()

	spans := recorder.Ended()
	if len(spans) != 3 {
		t.Fatalf("%d spans, want the 2 queries and their parent", len(spans))
	}
	update, failed := spans[0], spans[1]
	if update.Name() != "db UPDATE" || update.Parent().SpanID() != parent.SpanContext().SpanID() {
		t.Errorf("span %q, parent %s", update.Name(), update.Parent().SpanID())
	}
	attrs := map[string]string{}
	for _, kv := range update.Attributes() {
		attrs[string(kv.Key)] = kv.Value.Emit()
	}
	if attrs["db.query.text"] != "UPDATE sim_tasks SET status = $2 WHERE id = $1" || attrs["db.system.name"] != "postgresql" ||
		attrs["db.response.rows_affected"] != "3" {
		t.Errorf("attributes %v", attrs)
	}
	for _, v := range attrs {
		if v == "secret" {
			t.Error("a span has a query's argument")
		}
	}
	if failed.Status().Code != codes.Error {
		t.Errorf("failed query's status %v", failed.Status())
	}
}

func TestQueryName(t *testing.T) {
	for statement, want := range map[string]string{
		"SELECT 1":                       "db SELECT",
		"\n\t  with x AS (SELECT 1) ...": "db WITH",
		"(SELECT 1) UNION (SELECT 2)":    "db SELECT",
		"begin":                          "db BEGIN",
		"":                               "db query",
		"sim_now()":                      "db query",
	} {
		if got := QueryName(statement); got != want {
			t.Errorf("%q: %q, want %q", statement, got, want)
		}
	}
}

func TestSampler(t *testing.T) {
	for arg, want := range map[string]string{
		"":     "TraceIDRatioBased{0.1}",
		"0.25": "TraceIDRatioBased{0.25}",
		"1":    "TraceIDRatioBased{1}",
		"2":    "TraceIDRatioBased{0.1}",
		"lots": "TraceIDRatioBased{0.1}",
	} {
		t.Setenv("OTEL_TRACES_SAMPLER_ARG", arg)
		if got := Sampler().Description(); !strings.HasPrefix(got, "ParentBased{root:"+want) {
			t.Errorf("%q: %s, want ParentBased with %s", arg, got, want)
		}
	}
}
