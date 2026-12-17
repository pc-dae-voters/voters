package votersapi

import (
	"context"
	"net/http"
	"sync"
)

// Session is a service user's session, e.g. the simulator's: it signs in when first used, and again when the token's
// refused, e.g. after the API restarted with a new signing key, and records each call in Calls.
type Session struct {
	Client   *Client
	Username string
	Secret   string
	Calls    *Calls

	mu    sync.Mutex
	token string
}

// NewSession is a session for the user, not yet signed in.
func NewSession(c *Client, username, secret string, calls *Calls) *Session {
	return &Session{Client: c, Username: username, Secret: secret, Calls: calls}
}

// signIn is the session's token, signing in if it has none or its token is stale, the one refused.
func (s *Session) signIn(ctx context.Context, stale string) (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.token != "" && s.token != stale {
		return s.token, nil
	}
	var token string
	err := s.Calls.Timed("login", func() (err error) {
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
	err = s.Calls.Timed(call, func() error { return s.Client.do(ctx, method, path, token, body, out) })
	if Status(err) != http.StatusUnauthorized {
		return err
	}
	if token, err = s.signIn(ctx, token); err != nil {
		return err
	}
	return s.Calls.Timed(call, func() error { return s.Client.do(ctx, method, path, token, body, out) })
}
