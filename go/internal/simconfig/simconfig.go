// Package simconfig reads the simulator's settings, the sim_config table (docs/spec/elections.md section 10.6), a JSON
// value for each dotted key. A missing or unreadable value takes the default the caller gives.
package simconfig

import (
	"context"
	"encoding/json"
	"sort"
	"strconv"

	"github.com/pc-dae-voters/voters/go/internal/db"
)

// Config is the settings, by key.
type Config map[string]json.RawMessage

// Load reads every setting.
func Load(ctx context.Context, q db.Querier) (Config, error) {
	rows, err := q.Query(ctx, "SELECT key, value FROM sim_config")
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	c := Config{}
	for rows.Next() {
		var key string
		var value []byte
		if err := rows.Scan(&key, &value); err != nil {
			return nil, err
		}
		c[key] = value
	}
	return c, rows.Err()
}

// Float is a number setting.
func (c Config) Float(key string, def float64) float64 {
	var v float64
	if raw, ok := c[key]; ok && json.Unmarshal(raw, &v) == nil {
		return v
	}
	return def
}

// Int is a whole number setting.
func (c Config) Int(key string, def int) int {
	return int(c.Float(key, float64(def)))
}

// Bool is a true or false setting.
func (c Config) Bool(key string, def bool) bool {
	var v bool
	if raw, ok := c[key]; ok && json.Unmarshal(raw, &v) == nil {
		return v
	}
	return def
}

// String is a text setting.
func (c Config) String(key string, def string) string {
	var v string
	if raw, ok := c[key]; ok && json.Unmarshal(raw, &v) == nil {
		return v
	}
	return def
}

// DefaultHourlyWeights is voting.hourlyWeights' default, by hour of polling day: peaks before work and in the evening.
var DefaultHourlyWeights = map[int]float64{7: 8, 8: 9, 9: 6, 10: 5, 11: 5, 12: 5, 13: 5, 14: 5, 15: 5, 16: 6, 17: 8, 18: 9,
	19: 9, 20: 8, 21: 7}

// HourlyWeights is voting.hourlyWeights, the relative share of the day's votes cast in each hour.
func (c Config) HourlyWeights() map[int]float64 {
	var raw map[string]float64
	if v, ok := c["voting.hourlyWeights"]; ok && json.Unmarshal(v, &raw) == nil && len(raw) > 0 {
		weights := map[int]float64{}
		for k, w := range raw {
			if h, err := strconv.Atoi(k); err == nil && h >= 0 && h < 24 && w >= 0 {
				weights[h] = w
			}
		}
		if len(weights) > 0 {
			return weights
		}
	}
	return DefaultHourlyWeights
}

// Hours is the weights' hours in order.
func Hours(weights map[int]float64) []int {
	hours := make([]int, 0, len(weights))
	for h := range weights {
		hours = append(hours, h)
	}
	sort.Ints(hours)
	return hours
}
