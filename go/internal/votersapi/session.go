package votersapi

import (
	"context"
	"net/http"
	"sync"
	"time"
)

// Session is a service user's session, e.g. the simulator's: it signs in when first used, and again when the token's
// refused, e.g. after the API restarted with a new signing key, and times each call, adding to Metric's counters
// api_<call>_requests_total, api_<call>_seconds_total and api_<call>_errors_total.
type Session struct {
	Client   *Client
	Username string
	Secret   string
	Metric   func(name string, value float64)

	mu    sync.Mutex
	token string
}

// NewSession is a session for the user, not yet signed in.
func NewSession(c *Client, username, secret string, metric func(string, float64)) *Session {
	return &Session{Client: c, Username: username, Secret: secret, Metric: metric}
}

// signIn is the session's token, signing in if it has none or its token is stale, the one refused.
func (s *Session) signIn(ctx context.Context, stale string) (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.token != "" && s.token != stale {
		return s.token, nil
	}
	var token string
	err := s.timed("login", func() (err error) {
		token, err = s.Client.Login(ctx, s.Username, s.Secret)
		return err
	})
	if err != nil {
		return "", err
	}
	s.token = token
	return token, nil
}

// Do calls the API as the session's user, the call's name for its metrics, signing in again once if the token's
// refused.
func (s *Session) Do(ctx context.Context, call, method, path string, body, out any) error {
	token, err := s.signIn(ctx, "")
	if err != nil {
		return err
	}
	err = s.timed(call, func() error { return s.Client.do(ctx, method, path, token, body, out) })
	if Status(err) != http.StatusUnauthorized {
		return err
	}
	if token, err = s.signIn(ctx, token); err != nil {
		return err
	}
	return s.timed(call, func() error { return s.Client.do(ctx, method, path, token, body, out) })
}

func (s *Session) timed(call string, f func() error) error {
	start := time.Now()
	err := f()
	if s.Metric != nil {
		s.Metric("api_"+call+"_requests_total", 1)
		s.Metric("api_"+call+"_seconds_total", time.Since(start).Seconds())
		if err != nil {
			s.Metric("api_"+call+"_errors_total", 1)
		}
	}
	return err
}
