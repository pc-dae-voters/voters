package manager

import "testing"

// days observes n days of the given seconds, with an hour's budget.
func days(a *autoscaler, n int, seconds float64, due int) {
	for i := 0; i < n; i++ {
		a.observe(seconds, 3600, due)
	}
}

func withBounds(t *testing.T, lo, hi int) {
	oldLo, oldHi := MinWorkers, MaxWorkers
	MinWorkers, MaxWorkers = lo, hi
	t.Cleanup(func() { MinWorkers, MaxWorkers = oldLo, oldHi })
}

func TestAutoscaleStart(t *testing.T) {
	withBounds(t, 1, 4)
	for current, want := range map[int]int{0: 1, 3: 3, 9: 4} {
		a := autoscaler{}
		a.start(current)
		if a.count != want {
			t.Errorf("start with %d ranges: %d workers, want %d", current, a.count, want)
		}
	}
}

func TestAutoscaleUpAndDown(t *testing.T) {
	withBounds(t, 1, 8)
	a := autoscaler{}
	a.start(1)
	days(&a, ScaleCooldown-1, 2400, 0)
	if a.count != 1 {
		t.Fatalf("changed within the cooldown, %d workers", a.count)
	}
	days(&a, 1, 2400, 0) // 67% of the budget
	if a.count != 2 {
		t.Fatalf("a busy day: %d workers, want 2", a.count)
	}
	days(&a, ScaleCooldown, 1200, 0) // twice as fast, 33%: no change
	if a.count != 2 {
		t.Fatalf("a moderate load: %d workers, want 2", a.count)
	}
	days(&a, ScaleCooldown*3, 100, 0) // 3%
	if a.count != 1 {
		t.Fatalf("an idle load: %d workers, want 1", a.count)
	}
}

func TestAutoscaleBehindDoubles(t *testing.T) {
	withBounds(t, 1, 8)
	a := autoscaler{}
	a.start(2)
	days(&a, ScaleCooldown, 600, 5)
	if a.count != 4 {
		t.Fatalf("5 days behind: %d workers, want 4", a.count)
	}
	// Twice as fast with 4, so still behind it doubles again, up to the most
	days(&a, ScaleCooldown, 300, 5)
	if a.count != 8 {
		t.Fatalf("still behind: %d workers, want 8", a.count)
	}
	days(&a, ScaleCooldown, 150, 5)
	if a.count != 8 {
		t.Fatalf("more than the most: %d workers", a.count)
	}
}

func TestAutoscaleSaturated(t *testing.T) {
	withBounds(t, 1, 8)
	a := autoscaler{}
	a.start(2)
	days(&a, ScaleCooldown, 600, 3)
	if a.count != 4 {
		t.Fatalf("behind: %d workers, want 4", a.count)
	}
	// No faster with 4, e.g. the database is the limit: it holds
	days(&a, ScaleCooldown*2, 600, 3)
	if a.count != 4 {
		t.Fatalf("saturated: %d workers, want 4", a.count)
	}
	if a.reason == "" {
		t.Error("no reason")
	}
}

func TestAutoscaleBounds(t *testing.T) {
	withBounds(t, 1, 8)
	a := autoscaler{}
	a.start(6)
	MaxWorkers = 3
	days(&a, 1, 100, 0)
	if a.count != 3 {
		t.Fatalf("over the most: %d workers, want 3", a.count)
	}
}
