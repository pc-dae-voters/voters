package tracing

import (
	"context"
	"strings"

	"github.com/jackc/pgx/v5"
	"go.opentelemetry.io/otel/attribute"
	"go.opentelemetry.io/otel/codes"
	"go.opentelemetry.io/otel/trace"
)

// QueryTracer is a pgx tracer that makes a span of each query run inside a span that is being recorded, e.g. a daily
// task's, and nothing otherwise, so the loops that poll the database while idle make no traces. A span has the
// statement, which has placeholders for its arguments, never their values, which can be a citizen's details.
type QueryTracer struct{}

// querySpan is the context key of a query's span, so TraceQueryEnd only ends the spans TraceQueryStart started.
type querySpan struct{}

// maxStatement is the most of a statement a span keeps.
const maxStatement = 2000

// TraceQueryStart starts the query's span, if the context's span is being recorded.
func (QueryTracer) TraceQueryStart(ctx context.Context, _ *pgx.Conn, data pgx.TraceQueryStartData) context.Context {
	if !trace.SpanFromContext(ctx).IsRecording() {
		return ctx
	}
	statement := strings.TrimSpace(data.SQL)
	if len(statement) > maxStatement {
		statement = statement[:maxStatement]
	}
	ctx, span := Tracer().Start(ctx, QueryName(statement), trace.WithSpanKind(trace.SpanKindClient),
		trace.WithAttributes(attribute.String("db.system.name", "postgresql"), attribute.String("db.query.text", statement)))
	return context.WithValue(ctx, querySpan{}, span)
}

// TraceQueryEnd ends the query's span, recording its error.
func (QueryTracer) TraceQueryEnd(ctx context.Context, _ *pgx.Conn, data pgx.TraceQueryEndData) {
	span, ok := ctx.Value(querySpan{}).(trace.Span)
	if !ok {
		return
	}
	if data.Err != nil {
		span.RecordError(data.Err)
		span.SetStatus(codes.Error, data.Err.Error())
	} else {
		span.SetAttributes(attribute.Int64("db.response.rows_affected", data.CommandTag.RowsAffected()))
	}
	span.End()
}

// QueryName is a query's span's name, its statement's first keyword, e.g. SELECT or WITH, so the names have only a
// few values.
func QueryName(statement string) string {
	fields := strings.Fields(statement)
	if len(fields) == 0 {
		return "db query"
	}
	keyword := strings.ToUpper(strings.TrimLeft(fields[0], "("))
	switch keyword {
	case "SELECT", "INSERT", "UPDATE", "DELETE", "WITH", "CALL", "COPY", "BEGIN", "COMMIT", "ROLLBACK", "LOCK",
		"TRUNCATE", "CREATE", "DROP", "ALTER", "SET", "SHOW", "VALUES", "MERGE":
		return "db " + keyword
	}
	return "db query"
}
