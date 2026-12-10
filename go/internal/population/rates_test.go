package population

import (
	"math"
	"math/rand/v2"
	"testing"
	"time"
)

func date(y, m, d int) time.Time { return time.Date(y, time.Month(m), d, 0, 0, 0, 0, time.UTC) }

func TestDraw(t *testing.T) {
	r := rand.New(rand.NewPCG(1, 2))
	total := 0
	for range 10000 {
		total += Draw(r, 0.25)
	}
	if total < 2300 || total > 2700 {
		t.Errorf("0.25 a day for 10,000 days: %d", total)
	}
	if Draw(r, 3) != 3 || Draw(r, 0) != 0 || Draw(r, -1) != 0 || Draw(r, math.NaN()) != 0 {
		t.Error("whole and empty expectations")
	}
	// The same seed, the same draws
	a, b := rand.New(rand.NewPCG(7, 7)), rand.New(rand.NewPCG(7, 7))
	for range 100 {
		if Draw(a, 1.5) != Draw(b, 1.5) {
			t.Fatal("not repeatable")
		}
	}
}

func TestDaily(t *testing.T) {
	if got := Daily(365250, 10); math.Abs(got-10) > 1e-9 {
		t.Errorf("Daily = %f", got)
	}
}

func TestMortality(t *testing.T) {
	yearly := func(age int) float64 { return 1 - math.Pow(1-Mortality(age, 0.00003, 0.1, 0.004), DaysPerYear) }
	if got := yearly(0); math.Abs(got-0.004) > 1e-6 {
		t.Errorf("infant %f", got)
	}
	if got := yearly(80); got < 0.07 || got > 0.1 {
		t.Errorf("at 80 %f", got)
	}
	prev := 0.0
	for age := 1; age < 110; age++ {
		p := Mortality(age, 0.00003, 0.1, 0.004)
		if p <= prev || p >= 1 {
			t.Fatalf("mortality at %d is %f", age, p)
		}
		prev = p
	}
}

func TestAges(t *testing.T) {
	if AgeOn(date(2000, 6, 15), date(2018, 6, 14)) != 17 || AgeOn(date(2000, 6, 15), date(2018, 6, 15)) != 18 {
		t.Error("AgeOn")
	}
	if !AddYears(date(2008, 2, 29), 18).Equal(date(2026, 2, 28)) || !AddYears(date(2008, 3, 1), 18).Equal(date(2026, 3, 1)) {
		t.Error("AddYears")
	}
}

func TestRegistration(t *testing.T) {
	registered := 0
	for id := 1; id <= 10000; id++ {
		if Registers(id, 0.9) {
			registered++
		}
		if d := RegistrationDelay(id, 30); d < 0 || d > 30 {
			t.Fatalf("delay %d", d)
		}
		if Registers(id, 0.9) != Registers(id, 0.9) || RegistrationDelay(id, 30) != RegistrationDelay(id, 30) {
			t.Fatal("not decided once")
		}
	}
	if registered < 8800 || registered > 9200 {
		t.Errorf("%d of 10,000 registered", registered)
	}
	if RegistrationDelay(5, 0) != 0 {
		t.Error("no delay")
	}
}

func TestPairs(t *testing.T) {
	women := []Person{{ID: 1, Born: date(1990, 1, 1)}, {ID: 2, Born: date(1960, 1, 1)}, {ID: 3, Born: date(2000, 1, 1)}}
	men := []Person{{ID: 10, Born: date(1999, 1, 1)}, {ID: 11, Born: date(1962, 1, 1)}}
	pairs := Pairs(women, men)
	if len(pairs) != 2 || pairs[0][0].ID != 2 || pairs[0][1].ID != 11 || pairs[1][0].ID != 1 || pairs[1][1].ID != 10 {
		t.Errorf("pairs %+v", pairs)
	}
}

func TestImmigrantStatus(t *testing.T) {
	r := rand.New(rand.NewPCG(3, 4))
	n := 0
	for range 10000 {
		if ImmigrantStatus(r) == "N" {
			n++
		}
	}
	if n < 8800 || n > 9200 {
		t.Errorf("%d naturalised", n)
	}
}
