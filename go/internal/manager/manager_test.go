package manager

import (
	"encoding/json"
	"testing"

	"github.com/pc-dae-voters/voters/go/internal/shard"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
)

func TestFixedWorkers(t *testing.T) {
	for value, want := range map[string]int{"1": 1, "5": 5, "0": 1, "40": 32, `"x"`: 1} {
		cfg := simconfig.Config{"workers.count": json.RawMessage(value)}
		if got, ok := fixedWorkers(cfg); !ok || got != want {
			t.Errorf("workers.count %s: %d %v, want %d", value, got, ok, want)
		}
	}
	if _, ok := fixedWorkers(simconfig.Config{}); ok {
		t.Error("no workers.count is fixed")
	}
}

func TestNeedsPlan(t *testing.T) {
	cs := []shard.Constituency{{ID: 1, Voters: 100}, {ID: 2, Voters: 100}, {ID: 3, Voters: 100}, {ID: 4, Voters: 100}}
	plan := shard.Plan(cs, 2)
	current := []shardRow{{shard: 0, ids: []int32{1, 2}, voters: 200}, {shard: 1, ids: []int32{3, 4}, voters: 200}}
	if needsPlan(current, plan, cs) {
		t.Error("a current, balanced plan needs planning")
	}
	if !needsPlan(nil, plan, cs) {
		t.Error("no ranges doesn't need planning")
	}
	if !needsPlan(current, shard.Plan(cs, 3), cs) {
		t.Error("a new worker count doesn't need planning")
	}
	if !needsPlan(current, plan, append(cs, shard.Constituency{ID: 5, Voters: 100})) {
		t.Error("a new constituency doesn't need planning")
	}
	unbalanced := []shard.Constituency{{ID: 1, Voters: 100}, {ID: 2, Voters: 100}, {ID: 3, Voters: 1000}, {ID: 4, Voters: 100}}
	if !needsPlan(current, shard.Plan(unbalanced, 2), unbalanced) {
		t.Error("unbalanced ranges don't need planning")
	}
}
