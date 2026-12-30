package requestid

import (
	"bytes"
	"context"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"testing"

	sdktrace "go.opentelemetry.io/otel/sdk/trace"
	"go.opentelemetry.io/otel/sdk/trace/tracetest"
)

var uuid = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`)

func TestNew(t *testing.T) {
	a, b := New(), New()
	if !uuid.MatchString(a) || !uuid.MatchString(b) || a == b {
		t.Fatalf("New() = %q, %q, want two different random UUIDs", a, b)
	}
	if !Valid(a) {
		t.Fatalf("Valid(%q) = false", a)
	}
}

func TestValid(t *testing.T) {
	for id, want := range map[string]bool{
		"":                                     false,
		"abc-123_X.y:z":                        true,
		"0f8fad5b-d9cb-469f-a165-70867728950e": true,
		strings.Repeat("a", 128):               true,
		strings.Repeat("a", 129):               false,
		"a b":                                  false,
		"a\nlevel=ERROR":                       false,
		`a"b`:                                  false,
		"é":                                    false,
	} {
		if got := Valid(id); got != want {
			t.Errorf("Valid(%q) = %v, want %v", id, got, want)
		}
	}
}

func serve(t *testing.T, header map[string]string) (ctx context.Context, res *httptest.ResponseRecorder) {
	t.Helper()
	h := Handler(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) { ctx = r.Context() }))
	req := httptest.NewRequest(http.MethodGet, "/internal/status", nil)
	for k, v := range header {
		req.Header.Set(k, v)
	}
	res = httptest.NewRecorder()
	h.ServeHTTP(res, req)
	return ctx, res
}

func TestHandlerMakesIDs(t *testing.T) {
	ctx, res := serve(t, nil)
	request := Request(ctx)
	if !uuid.MatchString(request) {
		t.Fatalf("request id %q, want a new UUID", request)
	}
	if Correlation(ctx) != request {
		t.Errorf("correlation id %q, want the request id %q", Correlation(ctx), request)
	}
	if res.Header().Get(RequestHeader) != request || res.Header().Get(CorrelationHeader) != request {
		t.Errorf("response headers %v, want the ids", res.Header())
	}
}

func TestHandlerKeepsCallersIDs(t *testing.T) {
	ctx, res := serve(t, map[string]string{RequestHeader: "req-1", CorrelationHeader: "corr-1"})
	if Request(ctx) != "req-1" || Correlation(ctx) != "corr-1" {
		t.Fatalf("ids %q, %q, want the caller's", Request(ctx), Correlation(ctx))
	}
	if res.Header().Get(RequestHeader) != "req-1" || res.Header().Get(CorrelationHeader) != "corr-1" {
		t.Errorf("response headers %v, want the caller's ids", res.Header())
	}
}

func TestHandlerReplacesInvalidIDs(t *testing.T) {
	ctx, _ := serve(t, map[string]string{RequestHeader: "bad id\n", CorrelationHeader: strings.Repeat("x", 200)})
	if !uuid.MatchString(Request(ctx)) || Correlation(ctx) != Request(ctx) {
		t.Fatalf("ids %q, %q, want a new request id, which is the correlation id", Request(ctx), Correlation(ctx))
	}
}

func TestHandlerTagsSpan(t *testing.T) {
	recorder := tracetest.NewSpanRecorder()
	provider := sdktrace.NewTracerProvider(sdktrace.WithSpanProcessor(recorder))
	h := Handler(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {}))
	req := httptest.NewRequest(http.MethodGet, "/", nil)
	req.Header.Set(CorrelationHeader, "corr-1")
	ctx, span := provider.Tracer("test").Start(req.Context(), "GET")
	h.ServeHTTP(httptest.NewRecorder(), req.WithContext(ctx))
	span.End()
	attrs := map[string]string{}
	for _, a := range recorder.Ended()[0].Attributes() {
		attrs[string(a.Key)] = a.Value.AsString()
	}
	if attrs["correlation.id"] != "corr-1" || !uuid.MatchString(attrs["request.id"]) {
		t.Errorf("span attributes %v, want the request and correlation ids", attrs)
	}
}

func TestTransport(t *testing.T) {
	var got []http.Header
	server := httptest.NewServer(http.HandlerFunc(func(_ http.ResponseWriter, r *http.Request) {
		got = append(got, r.Header.Clone())
	}))
	defer server.Close()
	client := &http.Client{Transport: Transport(http.DefaultTransport)}
	call := func(ctx context.Context) {
		req, _ := http.NewRequestWithContext(ctx, http.MethodGet, server.URL, nil)
		res, err := client.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
		if req.Header.Get(RequestHeader) != "" {
			t.Error("the caller's request was changed")
		}
	}
	ctx := Start(context.Background())
	call(ctx)
	call(ctx)
	call(context.Background())
	if got[0].Get(CorrelationHeader) != Correlation(ctx) || got[1].Get(CorrelationHeader) != Correlation(ctx) {
		t.Errorf("correlation ids %q, %q, want the context's %q", got[0].Get(CorrelationHeader),
			got[1].Get(CorrelationHeader), Correlation(ctx))
	}
	if !uuid.MatchString(got[0].Get(RequestHeader)) || got[0].Get(RequestHeader) == got[1].Get(RequestHeader) {
		t.Errorf("request ids %q, %q, want a new one for each call", got[0].Get(RequestHeader), got[1].Get(RequestHeader))
	}
	if got[2].Get(CorrelationHeader) != "" || got[2].Get(RequestHeader) == "" {
		t.Errorf("without a correlation id, headers %v, want only a request id", got[2])
	}
}

func TestStart(t *testing.T) {
	a, b := Start(context.Background()), Start(context.Background())
	if !uuid.MatchString(Correlation(a)) || Correlation(a) == Correlation(b) || Request(a) != "" {
		t.Errorf("Start gave %q and %q, request %q, want two new correlation ids and no request id",
			Correlation(a), Correlation(b), Request(a))
	}
	if Correlation(context.Background()) != "" || Attributes(context.Background()) != nil {
		t.Error("a context without ids has ids")
	}
}

func TestLogHandler(t *testing.T) {
	var out bytes.Buffer
	log := slog.New(LogHandler(slog.NewJSONHandler(&out, nil))).With("mode", "worker")
	provider := sdktrace.NewTracerProvider()
	ctx, span := provider.Tracer("test").Start(With(context.Background(), "req-1", "corr-1"), "tick")
	log.InfoContext(ctx, "task done")
	span.End()
	log.Info("no context")

	lines := strings.Split(strings.TrimSpace(out.String()), "\n")
	var first, second map[string]any
	if err := json.Unmarshal([]byte(lines[0]), &first); err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal([]byte(lines[1]), &second); err != nil {
		t.Fatal(err)
	}
	want := map[string]any{"mode": "worker", "requestId": "req-1", "correlationId": "corr-1",
		"traceId": span.SpanContext().TraceID().String(), "spanId": span.SpanContext().SpanID().String()}
	for k, v := range want {
		if first[k] != v {
			t.Errorf("%s = %v, want %v, in %s", k, first[k], v, lines[0])
		}
	}
	for _, k := range []string{"requestId", "correlationId", "traceId", "spanId"} {
		if _, ok := second[k]; ok {
			t.Errorf("a record without a context has %s: %s", k, lines[1])
		}
	}
}
