// Package requestid gives the programs' work request and correlation ids, and puts them, with the trace and span ids,
// in the logs:
//
//   - a request id, X-Request-ID, names one HTTP request. A server takes the caller's, if it is valid, or makes one,
//     and returns it in the response, so the caller's and the server's logs of a call have the same id. A client
//     sends a new one with each call
//   - a correlation id, X-Correlation-ID, names a unit of work, e.g. a sim-api request, a tick or a daily task, and
//     goes with every call made for it, so the logs of all the services it reaches can be found with one id, even
//     when the work is many traces, e.g. a daily task's ballots
//   - the trace and span ids are OpenTelemetry's, see the tracing package, in the logs only when there is a span
//
// The ids are logged, and are attributes of the request's span, never a span's name or a metric's label.
package requestid

import (
	"context"
	"crypto/rand"
	"fmt"
	"log/slog"
	"net/http"

	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/trace"
)

const (
	// RequestHeader is the request id's header.
	RequestHeader = "X-Request-ID"
	// CorrelationHeader is the correlation id's header.
	CorrelationHeader = "X-Correlation-ID"
	// maxLength is the longest id taken from a caller.
	maxLength = 128
)

type ids struct{ request, correlation string }

type key struct{}

// New is a new id, a random UUID.
func New() string {
	var b [16]byte
	_, _ = rand.Read(b[:])
	b[6] = b[6]&0x0f | 0x40
	b[8] = b[8]&0x3f | 0x80
	return fmt.Sprintf("%x-%x-%x-%x-%x", b[0:4], b[4:6], b[6:8], b[8:10], b[10:])
}

// Valid is whether an id from a caller can be used: 1 to 128 letters, digits, '.', '_', ':' or '-', so it can't
// break a log line or a header.
func Valid(id string) bool {
	if id == "" || len(id) > maxLength {
		return false
	}
	for _, c := range id {
		switch {
		case c >= 'a' && c <= 'z', c >= 'A' && c <= 'Z', c >= '0' && c <= '9', c == '.', c == '_', c == ':', c == '-':
		default:
			return false
		}
	}
	return true
}

// Start is ctx with a new correlation id, for a unit of work that isn't a request, e.g. a tick.
func Start(ctx context.Context) context.Context {
	return context.WithValue(ctx, key{}, ids{correlation: New()})
}

// With is ctx with the request and correlation ids.
func With(ctx context.Context, request, correlation string) context.Context {
	return context.WithValue(ctx, key{}, ids{request: request, correlation: correlation})
}

// Request is the request id of the request ctx is serving, "" if none.
func Request(ctx context.Context) string {
	v, _ := ctx.Value(key{}).(ids)
	return v.request
}

// Correlation is ctx's correlation id, "" if none.
func Correlation(ctx context.Context) string {
	v, _ := ctx.Value(key{}).(ids)
	return v.correlation
}

// Attributes are ctx's ids as span attributes.
func Attributes(ctx context.Context) []attribute.KeyValue {
	var attrs []attribute.KeyValue
	if id := Request(ctx); id != "" {
		attrs = append(attrs, attribute.String("request.id", id))
	}
	if id := Correlation(ctx); id != "" {
		attrs = append(attrs, attribute.String("correlation.id", id))
	}
	return attrs
}

// Handler gives each request h serves its request and correlation ids: the caller's, if they're valid, or new ones, a
// new request's correlation id being its request id. They're in the request's context, the response's headers and the
// attributes of the request's span, if it has one, so wrap Handler in tracing.Handler.
func Handler(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		request := r.Header.Get(RequestHeader)
		if !Valid(request) {
			request = New()
		}
		correlation := r.Header.Get(CorrelationHeader)
		if !Valid(correlation) {
			correlation = request
		}
		w.Header().Set(RequestHeader, request)
		w.Header().Set(CorrelationHeader, correlation)
		ctx := With(r.Context(), request, correlation)
		trace.SpanFromContext(ctx).SetAttributes(Attributes(ctx)...)
		h.ServeHTTP(w, r.WithContext(ctx))
	})
}

// Transport sends the request context's correlation id, if it has one, and a new request id with each request made
// through base, e.g. to voters-api.
func Transport(base http.RoundTripper) http.RoundTripper {
	return roundTripper{base: base}
}

type roundTripper struct{ base http.RoundTripper }

func (t roundTripper) RoundTrip(r *http.Request) (*http.Response, error) {
	r = r.Clone(r.Context())
	if r.Header.Get(RequestHeader) == "" {
		r.Header.Set(RequestHeader, New())
	}
	if id := Correlation(r.Context()); id != "" && r.Header.Get(CorrelationHeader) == "" {
		r.Header.Set(CorrelationHeader, id)
	}
	return t.base.RoundTrip(r)
}

// LogHandler adds the record's context's ids to each record h handles: traceId and spanId, when there is a span,
// requestId and correlationId. Log with the context, e.g. log.InfoContext(ctx, ...), for them to be added.
func LogHandler(h slog.Handler) slog.Handler {
	return logHandler{h}
}

type logHandler struct{ slog.Handler }

func (h logHandler) Handle(ctx context.Context, r slog.Record) error {
	if sc := trace.SpanContextFromContext(ctx); sc.IsValid() {
		r.AddAttrs(slog.String("traceId", sc.TraceID().String()), slog.String("spanId", sc.SpanID().String()))
	}
	if id := Request(ctx); id != "" {
		r.AddAttrs(slog.String("requestId", id))
	}
	if id := Correlation(ctx); id != "" {
		r.AddAttrs(slog.String("correlationId", id))
	}
	return h.Handler.Handle(ctx, r)
}

func (h logHandler) WithAttrs(attrs []slog.Attr) slog.Handler {
	return logHandler{h.Handler.WithAttrs(attrs)}
}

func (h logHandler) WithGroup(name string) slog.Handler {
	return logHandler{h.Handler.WithGroup(name)}
}
