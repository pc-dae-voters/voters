package manager

import (
	"testing"
	"time"
)

const refused = `population: deaths: Post "http://voters-api:8080/api/auth/login": dial tcp 10.96.132.153:8080: connect: connection refused`
const notNull = `nominations: ERROR: null value in column "party_id" violates not-null constraint (SQLSTATE 23502)`

func TestBackoff(t *testing.T) {
	for attempts, want := range map[int]time.Duration{0: 0, 1: 10 * time.Second, 2: time.Minute, 3: 5 * time.Minute, 10: 5 * time.Minute} {
		if got := Backoff(attempts); got != want {
			t.Errorf("Backoff(%d) = %s, want %s", attempts, got, want)
		}
	}
}

func TestRetryDecision(t *testing.T) {
	now := time.Date(2026, 12, 25, 22, 0, 0, 0, time.UTC)
	ago := func(d time.Duration) time.Time { return now.Add(-d) }
	for name, c := range map[string]struct {
		task               failedTask
		due, wait, stopped bool
		next               time.Time
	}{
		"failed just now, waits for its first backoff": {task: failedTask{attempts: 1, finished: ago(time.Second), err: refused},
			wait: true, next: now.Add(9 * time.Second)},
		"failed 10s ago, retried": {task: failedTask{attempts: 1, finished: ago(10 * time.Second), err: notNull}, due: true},
		"second failure 30s ago, waits for a minute": {task: failedTask{attempts: 2, finished: ago(30 * time.Second), err: refused},
			wait: true, next: now.Add(30 * time.Second)},
		"second failure a minute ago, retried":            {task: failedTask{attempts: 2, finished: ago(time.Minute), err: notNull}, due: true},
		"third deterministic failure stops":               {task: failedTask{attempts: 3, finished: ago(time.Minute), err: notNull}, stopped: true},
		"a stop is retried by itself after its cool-down": {task: failedTask{attempts: 3, finished: ago(StopCoolDown), err: notNull}, due: true},
		"and again after each cool-down":                  {task: failedTask{attempts: 7, finished: ago(StopCoolDown + time.Second), err: notNull}, due: true},
		"third transient failure waits 5 minutes": {task: failedTask{attempts: 3, finished: ago(time.Minute), err: refused},
			wait: true, next: now.Add(4 * time.Minute)},
		"transient failures retry for as long as they last": {task: failedTask{attempts: 40, finished: ago(5 * time.Minute), err: refused}, due: true},
	} {
		due, waiting, next, stopped, resume := retryDecision([]failedTask{c.task}, now)
		if c.stopped && !resume.Equal(c.task.finished.Add(StopCoolDown)) {
			t.Errorf("%s: resumes at %s, want %s", name, resume, c.task.finished.Add(StopCoolDown))
		}
		if (len(due) == 1) != c.due || (len(waiting) == 1) != c.wait || (len(stopped) == 1) != c.stopped {
			t.Errorf("%s: due %d, waiting %d, stopped %d", name, len(due), len(waiting), len(stopped))
		}
		if !next.Equal(c.next) {
			t.Errorf("%s: next retry %s, want %s", name, next, c.next)
		}
	}
}

// A voters API outage shorter than the backoffs doesn't use up a task's attempts within seconds, as it did when
// failed tasks were retried at the next tick
func TestShortOutageDoesNotStop(t *testing.T) {
	start := time.Date(2026, 12, 25, 22, 0, 0, 0, time.UTC)
	outage := 30 * time.Second
	task := failedTask{}
	// Tick every second for 10 minutes, the task fails while the API is down and succeeds after
	for now := start; now.Before(start.Add(10 * time.Minute)); now = now.Add(time.Second) {
		if task.attempts > 0 {
			due, _, _, stopped, _ := retryDecision([]failedTask{task}, now)
			if len(stopped) > 0 {
				t.Fatalf("stopped at %s after %d attempts", now.Sub(start), task.attempts)
			}
			if len(due) == 0 {
				continue
			}
		}
		task.attempts++
		if now.Sub(start) >= outage {
			if task.attempts > MaxAttempts {
				t.Errorf("took %d attempts", task.attempts)
			}
			return
		}
		task.finished, task.err = now, notNull
	}
	t.Fatal("never succeeded")
}
