package manager

import (
	"fmt"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/simconfig"
)

// The worker count, see docs/spec/elections.md section 10.3: workers.count if it's set through sim-api, otherwise the
// manager chooses it, from MinWorkers to MaxWorkers, so each simulated day is processed in a small share of the real
// time it lasts. It adds a worker when a day takes more than ScaleUpLoad of that time or another day is already due,
// doubling them while two or more are, and removes one when a day takes less than ScaleDownLoad. It stops adding them when the last ones
// didn't make the days ScaleGain faster, e.g. as the database is the limit.

var (
	// MinWorkers and MaxWorkers bound the chosen worker count, sim-engine's --min-workers and --max-workers
	MinWorkers = 1
	MaxWorkers = 4
)

const (
	// ScaleCooldown is how many days are processed at a worker count before it changes again
	ScaleCooldown = 3
	// ScaleUpLoad and ScaleDownLoad are the shares of a simulated day's real time spent processing it that add and
	// remove workers
	ScaleUpLoad   = 0.5
	ScaleDownLoad = 0.15
	// ScaleGain is how much faster, at most this share of the time, the days must be with the workers last added for
	// more to be added
	ScaleGain = 0.9
	// ScaleMemory is how many processed days a worker count's day time is remembered for
	ScaleMemory = 30
)

// dayTime is a worker count's smoothed time to process a day, and when it was last measured.
type dayTime struct {
	seconds float64
	day     int
}

// autoscaler chooses the worker count. It's only used by the manager's tick.
type autoscaler struct {
	count, previous int
	daysAt, days    int
	times           map[int]dayTime
	reason          string
}

// fixedWorkers is workers.count, 1 to 32, and whether it's set.
func fixedWorkers(cfg simconfig.Config) (int, bool) {
	if _, ok := cfg["workers.count"]; !ok {
		return 0, false
	}
	return min(max(cfg.Int("workers.count", 1), 1), 32), true
}

// bounds is MinWorkers to MaxWorkers, 1 to 32.
func bounds() (int, int) {
	lo := min(max(MinWorkers, 1), 32)
	return lo, min(max(MaxWorkers, lo), 32)
}

// start sets the first count: the current ranges' count, so a restarted manager keeps it, within the bounds.
func (a *autoscaler) start(current int) {
	if a.count > 0 {
		return
	}
	lo, hi := bounds()
	a.count, a.reason = min(max(current, lo), hi), "starting"
	a.times = map[int]dayTime{}
}

// recent is the count's day time, if it was measured in the last ScaleMemory days.
func (a *autoscaler) recent(count int) (float64, bool) {
	t, ok := a.times[count]
	return t.seconds, ok && a.days-t.day <= ScaleMemory
}

func (a *autoscaler) set(count int, reason string) {
	a.previous, a.count, a.daysAt, a.reason = a.count, count, 0, reason
}

// observe records a day processed in seconds at the current count, budget being the real seconds a simulated day
// lasts and due how many more days are already due, and changes the count if it should.
func (a *autoscaler) observe(seconds, budget float64, due int) {
	behind := due > 0
	a.days++
	a.daysAt++
	t, ok := a.times[a.count]
	if ok && a.days-t.day <= ScaleMemory {
		t.seconds = 0.7*t.seconds + 0.3*seconds
	} else {
		t.seconds = seconds
	}
	t.day = a.days
	a.times[a.count] = t

	lo, hi := bounds()
	if a.count < lo || a.count > hi {
		a.set(min(max(a.count, lo), hi), fmt.Sprintf("within %d to %d", lo, hi))
		return
	}
	if a.daysAt < ScaleCooldown {
		return
	}
	load := 0.0
	if budget > 0 {
		load = t.seconds / budget
	}
	switch {
	case (behind || load > ScaleUpLoad) && a.count < hi:
		if before, ok := a.recent(a.previous); ok && a.previous < a.count && t.seconds > ScaleGain*before {
			a.reason = fmt.Sprintf("held at %d, the last workers added didn't make the days faster", a.count)
			return
		}
		if after, ok := a.recent(a.count + 1); ok && after > ScaleGain*t.seconds {
			a.reason = fmt.Sprintf("held at %d, more workers didn't make the days faster", a.count)
			return
		}
		switch {
		case due > 1:
			a.set(min(hi, a.count*2), fmt.Sprintf("%d days behind", due))
		case behind:
			a.set(a.count+1, "a day behind")
		default:
			a.set(a.count+1, fmt.Sprintf("a day takes %.0f%% of its real time", load*100))
		}
	case !behind && load < ScaleDownLoad && a.count > lo:
		a.set(a.count-1, fmt.Sprintf("a day takes %.0f%% of its real time", load*100))
	}
}

// workerCount is the worker count to use: workers.count, or the autoscaler's.
func (m *Manager) workerCount(cfg simconfig.Config, current int) int {
	if n, ok := fixedWorkers(cfg); ok {
		return n
	}
	m.auto.start(current)
	return m.auto.count
}

// dayDone gives the autoscaler a processed day, unless the manager restarted while processing it.
func (m *Manager) dayDone(cfg simconfig.Config, day time.Time, c clockRow) {
	if _, ok := fixedWorkers(cfg); ok || !m.dayStart.date.Equal(day) || m.auto.count == 0 {
		return
	}
	budget := 0.0
	if c.effective > 0 {
		budget = 86400 / c.effective
	}
	// The days already due after this one
	due := int(c.today.Sub(day).Hours() / 24)
	m.auto.observe(time.Since(m.dayStart.at).Seconds(), budget, due)
}
