package manager

import (
	"encoding/json"
	"io"
	"net/http"
	"strconv"
)

// Handle adds the internal API, for sim-api only, on the cluster network:
//
//	GET  /internal/status      the clock, ranges and tasks
//	POST /internal/reload      read the settings again now, after sim-api changes them
//	POST /internal/retry       give the failed daily tasks their attempts again and run them now, {"retried": n}
//	POST /internal/projection  ?electionId=, the body forecast settings: projected seats, without saving
func (m *Manager) Handle(mux *http.ServeMux) {
	mux.HandleFunc("GET /internal/status", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, http.StatusOK, m.Status())
	})
	mux.HandleFunc("POST /internal/reload", func(w http.ResponseWriter, r *http.Request) {
		m.Reload()
		w.WriteHeader(http.StatusNoContent)
	})
	mux.HandleFunc("POST /internal/retry", func(w http.ResponseWriter, r *http.Request) {
		n, err := m.RetryFailed(r.Context())
		if err != nil {
			writeJSON(w, http.StatusServiceUnavailable, map[string]string{"detail": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]int64{"retried": n})
	})
	mux.HandleFunc("POST /internal/projection", func(w http.ResponseWriter, r *http.Request) {
		if m.Project == nil {
			writeJSON(w, http.StatusNotImplemented, map[string]string{"detail": "projections aren't available"})
			return
		}
		id, err := strconv.Atoi(r.URL.Query().Get("electionId"))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"detail": "electionId is required"})
			return
		}
		body, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"detail": err.Error()})
			return
		}
		result, err := m.Project(r.Context(), id, body)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]string{"detail": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, result)
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
