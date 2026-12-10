package vacancies

import (
	"testing"
	"time"
)

func TestFourthThursdayAfter(t *testing.T) {
	for _, tc := range []struct{ vacated, want string }{
		{"2027-02-08", "2027-03-04"}, // Monday
		{"2027-02-11", "2027-03-11"}, // a Thursday counts from the next one
		{"2027-02-10", "2027-03-04"}, // Wednesday, the next day is the first Thursday
		{"2027-02-12", "2027-03-11"}, // Friday
		{"2027-12-20", "2028-01-13"}, // across the year end
		{"2028-02-03", "2028-03-02"}, // across a leap February
	} {
		vacated, _ := time.Parse(time.DateOnly, tc.vacated)
		got := FourthThursdayAfter(vacated).Format(time.DateOnly)
		if got != tc.want {
			t.Errorf("FourthThursdayAfter(%s) = %s, want %s", tc.vacated, got, tc.want)
		}
		if d, _ := time.Parse(time.DateOnly, got); d.Weekday() != time.Thursday {
			t.Errorf("%s is a %s", got, d.Weekday())
		}
	}
}
