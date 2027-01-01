// Package votersapi is a client for the voters API, which the simulator uses to act as the citizens do, so a simulation
// is a load test of the API too, see docs/spec/elections.md section 10.5.
package votersapi

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/requestid"
	"github.com/pc-dae-voters/voters/go/internal/tracing"
)

// Client calls the voters API at BaseURL, e.g. http://voters-api:8080.
type Client struct {
	BaseURL string
	HTTP    *http.Client
}

// New is a client with the most connections to the API that will be open at once. Its calls pass on the trace
// context, so voters-api's spans join the caller's trace, and the correlation id, with a new request id, see
// requestid.Transport.
func New(baseURL string, conns int) *Client {
	t := http.DefaultTransport.(*http.Transport).Clone()
	t.MaxIdleConns, t.MaxIdleConnsPerHost = conns, conns
	return &Client{BaseURL: strings.TrimRight(baseURL, "/"), HTTP: &http.Client{Timeout: 30 * time.Second, Transport: tracing.Transport(requestid.Transport(t))}}
}

// StatusError is a response other than 2xx.
type StatusError struct {
	Method, Path string
	Status       int
	Body         string
}

func (e *StatusError) Error() string {
	return fmt.Sprintf("%s %s: %d %s", e.Method, e.Path, e.Status, e.Body)
}

// Status is the response status of a StatusError, 0 for other errors, e.g. the API couldn't be reached.
func Status(err error) int {
	var se *StatusError
	if errors.As(err, &se) {
		return se.Status
	}
	return 0
}

// Call calls the API as the token's user, decoding a 2xx response's body into out, unless out is nil. The token is sent
// as a bearer token, none if it's empty. A response other than 2xx is a StatusError.
func (c *Client) Call(ctx context.Context, method, path, token string, body, out any) error {
	return c.do(ctx, method, path, token, body, out)
}

func (c *Client) do(ctx context.Context, method, path, token string, body, out any) error {
	var r io.Reader
	if body != nil {
		b, err := json.Marshal(body)
		if err != nil {
			return err
		}
		r = bytes.NewReader(b)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.BaseURL+path, r)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "application/json")
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := c.HTTP.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode/100 != 2 {
		b, _ := io.ReadAll(io.LimitReader(resp.Body, 300))
		return &StatusError{Method: method, Path: path, Status: resp.StatusCode, Body: strings.TrimSpace(string(b))}
	}
	if out == nil {
		_, err := io.Copy(io.Discard, resp.Body)
		return err
	}
	return json.NewDecoder(resp.Body).Decode(out)
}

// Login signs in, returning the token.
func (c *Client) Login(ctx context.Context, username, password string) (string, error) {
	var t struct {
		Token string `json:"token"`
	}
	if err := c.do(ctx, http.MethodPost, "/api/auth/login", "", map[string]any{"username": username, "password": password}, &t); err != nil {
		return "", err
	}
	if t.Token == "" {
		return "", errors.New("POST /api/auth/login: no token")
	}
	return t.Token, nil
}

// Ballot is the signed in citizen's ballot, GET /api/ballot.
type Ballot struct {
	ContestID  int  `json:"contestId"`
	Open       bool `json:"open"`
	Voted      bool `json:"voted"`
	Candidates []struct {
		ID int `json:"id"`
	} `json:"candidates"`
}

// Ballot is the signed in citizen's open, or next, contest.
func (c *Client) Ballot(ctx context.Context, token string) (Ballot, error) {
	var b Ballot
	err := c.do(ctx, http.MethodGet, "/api/ballot", token, nil, &b)
	return b, err
}

// Vote casts the signed in citizen's vote.
func (c *Client) Vote(ctx context.Context, token string, contestID, candidateID int) error {
	return c.do(ctx, http.MethodPost, "/api/ballot", token, map[string]int{"contestId": contestID, "candidateId": candidateID}, nil)
}

// Logout ends the token's session.
func (c *Client) Logout(ctx context.Context, token string) error {
	return c.do(ctx, http.MethodPost, "/api/auth/logout", token, nil, nil)
}
