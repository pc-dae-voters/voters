package nominations

import "testing"

func TestApplies(t *testing.T) {
	cases := []struct {
		autoFill, typ string
		want          bool
	}{
		{"NATIONAL_AND_BY_ELECTION", "NATIONAL", true},
		{"NATIONAL_AND_BY_ELECTION", "BY_ELECTION", true},
		{"NATIONAL", "BY_ELECTION", false},
		{"BY_ELECTION", "BY_ELECTION", true},
		{"NONE", "NATIONAL", false},
		{"", "NATIONAL", true},
	}
	for _, c := range cases {
		if got := Applies(c.autoFill, c.typ); got != c.want {
			t.Errorf("Applies(%q, %q) = %v", c.autoFill, c.typ, got)
		}
	}
}
