package voting

import (
	"math"
	"testing"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/simconfig"
)

func TestCDF(t *testing.T) {
	w := simconfig.DefaultHourlyWeights
	open, close := 7*time.Hour, 22*time.Hour
	total := 0.0
	for _, v := range w {
		total += v
	}
	cases := []struct {
		now  time.Duration
		want float64
	}{
		{6 * time.Hour, 0},
		{7 * time.Hour, 0},
		{8 * time.Hour, 8 / total},
		{8*time.Hour + 30*time.Minute, (8 + 4.5) / total},
		{22 * time.Hour, 1},
		{23 * time.Hour, 1},
	}
	for _, c := range cases {
		if got := CDF(w, open, close, c.now); math.Abs(got-c.want) > 1e-9 {
			t.Errorf("CDF(%v) = %f, want %f", c.now, got, c.want)
		}
	}
	// Polls that close early only count their hours
	if got := CDF(w, open, 9*time.Hour, 8*time.Hour); math.Abs(got-8.0/17) > 1e-9 {
		t.Errorf("early close %f", got)
	}
	// No weights in polling hours: evenly
	if got := CDF(map[int]float64{3: 1}, open, close, 14*time.Hour+30*time.Minute); math.Abs(got-0.5) > 1e-9 {
		t.Errorf("even %f", got)
	}
	prev := 0.0
	for m := 7 * 60; m <= 22*60; m += 7 {
		got := CDF(w, open, close, time.Duration(m)*time.Minute)
		if got < prev {
			t.Fatalf("CDF falls at %d minutes", m)
		}
		prev = got
	}
}

func TestTarget(t *testing.T) {
	if got := Target(0.6, 1000, 0.5); got != 300 {
		t.Errorf("target %d", got)
	}
	if got := Target(0.6, 1000, 0); got != 0 {
		t.Errorf("target %d", got)
	}
}
