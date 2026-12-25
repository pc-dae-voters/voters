// Package transient tells errors that are likely to clear by themselves, e.g. the voters API restarting or a network
// blip, from those that will fail the same way again, e.g. a bad setting or a data problem. The manager only has a
// failed task's error text, from sim_tasks.error, so it works on the text, and the worker uses the same test.
package transient

import (
	"regexp"
	"strings"
)

// The texts of errors that come from the network, a server that's unavailable for a while, or a database conflict
var phrases = []string{
	"connection refused",
	"connection reset",
	"broken pipe",
	"i/o timeout",
	"timeout",
	"deadline exceeded",
	"unexpected eof",
	"no such host",
	"temporary failure in name resolution",
	"network is unreachable",
	"no route to host",
	"server closed idle connection",
	"too many connections",
	"the database system is starting up",
	"the database system is shutting down",
	"deadlock detected",
	"could not serialize access",
	"sqlstate 40001",
	"sqlstate 40p01",
	"sqlstate 57p01",
	"sqlstate 53300",
}

// A votersapi.StatusError's text, "<METHOD> <path>: <status> <body>", with a 5xx status or 429
var statusRE = regexp.MustCompile(`^[A-Z]+ /\S*: (5\d\d|429)\b|: [A-Z]+ /\S*: (5\d\d|429)\b`)

// Error is whether an error's text says it's likely to clear by itself, so the task is worth retrying for as long as
// it takes.
func Error(text string) bool {
	if text == "" {
		return false
	}
	lower := strings.ToLower(text)
	for _, p := range phrases {
		if strings.Contains(lower, p) {
			return true
		}
	}
	return statusRE.MatchString(text)
}
