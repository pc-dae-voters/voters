package votersmcp

import "sort"

// DefaultLimit is how many rows a tool returns when the caller doesn't say, MaxLimit the most it returns.
const (
	DefaultLimit = 20
	MaxLimit     = 50
	// MaxItems is the most items any list or object in a result keeps, e.g. a forecast's turnout by constituency.
	MaxItems = 100
	// MaxBytes is the largest result a tool returns, a larger one is an error asking for a narrower question.
	MaxBytes = 256 * 1024
)

// limitOf is the rows to ask for: the caller's limit, DefaultLimit if it's not set, at most MaxLimit.
func limitOf(limit int) int {
	switch {
	case limit <= 0:
		return DefaultLimit
	case limit > MaxLimit:
		return MaxLimit
	}
	return limit
}

// bound is v, decoded JSON, with every list and object cut to max items, and whether anything was cut. A list keeps
// its first items, or, if latest, its last, e.g. a time series ordered by date. An object keeps its keys in sorted
// order, so the result is the same each time.
func bound(v any, max int, latest bool) (any, bool) {
	switch t := v.(type) {
	case []any:
		truncated := false
		if len(t) > max {
			if latest {
				t = t[len(t)-max:]
			} else {
				t = t[:max]
			}
			truncated = true
		}
		out := make([]any, len(t))
		for i, item := range t {
			var cut bool
			out[i], cut = bound(item, max, latest)
			truncated = truncated || cut
		}
		return out, truncated
	case map[string]any:
		keys := make([]string, 0, len(t))
		for k := range t {
			keys = append(keys, k)
		}
		truncated := false
		if len(keys) > max {
			sort.Strings(keys)
			keys = keys[:max]
			truncated = true
		}
		out := make(map[string]any, len(keys))
		for _, k := range keys {
			var cut bool
			out[k], cut = bound(t[k], max, latest)
			truncated = truncated || cut
		}
		return out, truncated
	}
	return v, false
}
