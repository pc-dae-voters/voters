package chat

import (
	"sync"
	"time"
)

// Limits are the chat's limits, which keep it within the Claude subscription it shares with the agents.
type Limits struct {
	// PerUserPerHour is the most questions a user may ask in an hour
	PerUserPerHour int
	// DailyTokens is the most tokens the whole service may use in a day, UTC, after which it refuses until the next
	DailyTokens int64
	// MaxToolCalls is the most tool calls Claude may make for one question, it is stopped after that
	MaxToolCalls int
	// MaxQuestion is the longest question, in bytes, and MaxConversation the longest conversation, the question and
	// the earlier turns sent with it, in bytes, and MaxTurns the most earlier turns
	MaxQuestion, MaxConversation, MaxTurns int
	// Concurrent is the most questions answered at once, each runs a Claude Code process
	Concurrent int
	// Timeout is the longest a question may take
	Timeout time.Duration
}

// DefaultLimits are the limits when none are set.
var DefaultLimits = Limits{PerUserPerHour: 20, DailyTokens: 2_000_000, MaxToolCalls: 12, MaxQuestion: 2000,
	MaxConversation: 24_000, MaxTurns: 20, Concurrent: 2, Timeout: 3 * time.Minute}

// rateLimiter counts each user's questions in the last hour.
type rateLimiter struct {
	mu    sync.Mutex
	limit int
	asked map[string][]time.Time
	now   func() time.Time
}

func newRateLimiter(limit int, now func() time.Time) *rateLimiter {
	return &rateLimiter{limit: limit, asked: map[string][]time.Time{}, now: now}
}

// allow records a question from user and returns true, or returns false and when they may ask again if they've asked
// their limit in the last hour.
func (l *rateLimiter) allow(user string) (bool, time.Duration) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	recent := l.asked[user][:0]
	for _, t := range l.asked[user] {
		if now.Sub(t) < time.Hour {
			recent = append(recent, t)
		}
	}
	if len(recent) >= l.limit {
		l.asked[user] = recent
		return false, time.Hour - now.Sub(recent[0])
	}
	l.asked[user] = append(recent, now)
	// Forget users who haven't asked for an hour
	if len(l.asked) > 1000 {
		for u, times := range l.asked {
			if len(times) == 0 || now.Sub(times[len(times)-1]) >= time.Hour {
				delete(l.asked, u)
			}
		}
	}
	return true, 0
}

// tokenBudget counts the tokens used today, UTC.
type tokenBudget struct {
	mu    sync.Mutex
	limit int64
	day   string
	used  int64
	now   func() time.Time
}

func (b *tokenBudget) today() string {
	return b.now().UTC().Format(time.DateOnly)
}

// exhausted is whether today's tokens are used up.
func (b *tokenBudget) exhausted() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	if d := b.today(); d != b.day {
		b.day, b.used = d, 0
	}
	return b.used >= b.limit
}

// add records tokens used.
func (b *tokenBudget) add(tokens int64) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if d := b.today(); d != b.day {
		b.day, b.used = d, 0
	}
	b.used += tokens
}
