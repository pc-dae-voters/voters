package worker

import "testing"

func TestOrdinal(t *testing.T) {
	for name, want := range map[string]int{"sim-worker-0": 0, "sim-worker-12": 12, "a-3": 3} {
		got, err := Ordinal(name)
		if err != nil || got != want {
			t.Errorf("Ordinal(%q) = %d, %v, want %d", name, got, err, want)
		}
	}
	for _, name := range []string{"laptop", "sim-worker-", "sim-worker-x"} {
		if _, err := Ordinal(name); err == nil {
			t.Errorf("Ordinal(%q) has no error", name)
		}
	}
}
