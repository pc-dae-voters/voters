// Package k8s is a small in-cluster Kubernetes client, using the service account's token and the standard library, as
// in the observability prober. The simulation manager uses it to scale the worker StatefulSet through its scale
// subresource.
package k8s

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"strings"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/tracing"
)

const (
	tokenFile     = "/var/run/secrets/kubernetes.io/serviceaccount/token"
	caFile        = "/var/run/secrets/kubernetes.io/serviceaccount/ca.crt"
	namespaceFile = "/var/run/secrets/kubernetes.io/serviceaccount/namespace"
)

// Client calls the Kubernetes API in its own namespace.
type Client struct {
	Host      string
	Namespace string
	token     string
	http      *http.Client
}

// InCluster builds a client from the mounted service account, an error outside a cluster.
func InCluster() (*Client, error) {
	host, port := os.Getenv("KUBERNETES_SERVICE_HOST"), os.Getenv("KUBERNETES_SERVICE_PORT")
	if host == "" || port == "" {
		return nil, fmt.Errorf("not running in a cluster, KUBERNETES_SERVICE_HOST and KUBERNETES_SERVICE_PORT aren't set")
	}
	token, err := os.ReadFile(tokenFile)
	if err != nil {
		return nil, fmt.Errorf("read the service account token: %w", err)
	}
	caPEM, err := os.ReadFile(caFile)
	if err != nil {
		return nil, fmt.Errorf("read the service account CA: %w", err)
	}
	pool := x509.NewCertPool()
	if !pool.AppendCertsFromPEM(caPEM) {
		return nil, fmt.Errorf("parse the service account CA")
	}
	namespace, err := os.ReadFile(namespaceFile)
	if err != nil {
		return nil, fmt.Errorf("read the service account namespace: %w", err)
	}
	return &Client{
		Host:      fmt.Sprintf("https://%s:%s", host, port),
		Namespace: strings.TrimSpace(string(namespace)),
		token:     strings.TrimSpace(string(token)),
		http: &http.Client{
			Timeout:   30 * time.Second,
			Transport: tracing.Transport(&http.Transport{TLSClientConfig: &tls.Config{RootCAs: pool, MinVersion: tls.VersionTLS12}}),
		},
	}, nil
}

// ScaleStatefulSet sets the named StatefulSet's replicas through its scale subresource.
func (c *Client) ScaleStatefulSet(ctx context.Context, name string, replicas int) error {
	body, err := json.Marshal(map[string]any{"spec": map[string]any{"replicas": replicas}})
	if err != nil {
		return err
	}
	url := fmt.Sprintf("%s/apis/apps/v1/namespaces/%s/statefulsets/%s/scale", c.Host, c.Namespace, name)
	req, err := http.NewRequestWithContext(ctx, http.MethodPatch, url, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+c.token)
	req.Header.Set("Content-Type", "application/merge-patch+json")
	req.Header.Set("Accept", "application/json")
	response, err := c.http.Do(req)
	if err != nil {
		return err
	}
	defer response.Body.Close()
	if response.StatusCode < http.StatusOK || response.StatusCode >= http.StatusMultipleChoices {
		snippet, _ := io.ReadAll(io.LimitReader(response.Body, 512))
		return fmt.Errorf("scale %s: status %d: %s", name, response.StatusCode, strings.TrimSpace(string(snippet)))
	}
	_, _ = io.Copy(io.Discard, response.Body)
	return nil
}
