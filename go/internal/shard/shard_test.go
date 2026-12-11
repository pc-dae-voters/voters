package shard

import (
	"math/rand/v2"
	"reflect"
	"testing"
)

func constituencies(n int, seed uint64) []Constituency {
	r := rand.New(rand.NewPCG(seed, 1))
	cs := make([]Constituency, n)
	for i := range cs {
		cs[i] = Constituency{ID: i + 1, Voters: 56000 + r.Int64N(28000)}
	}
	return cs
}

func TestPlanCoversEveryConstituencyInOrder(t *testing.T) {
	cs := constituencies(650, 7)
	for count := 1; count <= 32; count++ {
		ranges := Plan(cs, count)
		if len(ranges) != count {
			t.Fatalf("count %d: %d ranges", count, len(ranges))
		}
		next := 1
		for i, r := range ranges {
			if len(r.IDs) == 0 {
				t.Fatalf("count %d: range %d is empty", count, i)
			}
			for _, id := range r.IDs {
				if id != next {
					t.Fatalf("count %d: range %d has %d, want %d", count, i, id, next)
				}
				next++
			}
		}
		if next != 651 {
			t.Fatalf("count %d: covered %d constituencies", count, next-1)
		}
	}
}

func TestPlanIsBalanced(t *testing.T) {
	cs := constituencies(650, 11)
	for count := 1; count <= 32; count++ {
		if got := Imbalance(Plan(cs, count)); got > 1.12 {
			t.Errorf("count %d: imbalance %.3f", count, got)
		}
	}
}

func TestPlanIsStable(t *testing.T) {
	cs := constituencies(650, 3)
	if !reflect.DeepEqual(Plan(cs, 5), Plan(cs, 5)) {
		t.Fatal("the same input gave different plans")
	}
}

func TestPlanWithFewConstituencies(t *testing.T) {
	cs := constituencies(3, 1)
	ranges := Plan(cs, 8)
	if len(ranges) != 3 {
		t.Fatalf("%d ranges for 3 constituencies", len(ranges))
	}
	if Plan(nil, 4) != nil {
		t.Fatal("a plan with no constituencies")
	}
}

func TestPlanWithEmptyConstituencies(t *testing.T) {
	cs := []Constituency{{1, 0}, {2, 0}, {3, 100}, {4, 0}, {5, 100}}
	ranges := Plan(cs, 2)
	if len(ranges) != 2 || ranges[0].Voters != 100 || ranges[1].Voters != 100 {
		t.Fatalf("plan %+v", ranges)
	}
}
