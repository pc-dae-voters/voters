package population

import (
	"hash/fnv"
	"math"
	"math/rand/v2"
	"sort"
	"time"
)

// DaysPerYear turns yearly rates into daily ones.
const DaysPerYear = 365.25

// Draw is a whole number of events with the expected value, the fraction rounded up at random, so small populations
// still have events.
func Draw(r *rand.Rand, expected float64) int {
	if expected <= 0 || math.IsNaN(expected) {
		return 0
	}
	n := math.Floor(expected)
	if r.Float64() < expected-n {
		n++
	}
	return int(n)
}

// Daily is the expected events in a day, for a yearly rate per thousand of the population.
func Daily(population int64, perThousand float64) float64 {
	return float64(population) * perThousand / 1000 / DaysPerYear
}

// Mortality is the chance of dying in a day at an age: the Gompertz law's yearly hazard A·e^(B·age), with the infant
// rate in the first year.
func Mortality(age int, a, b, infant float64) float64 {
	hazard := a * math.Exp(b*float64(age))
	if age < 1 {
		// infant is a yearly probability
		hazard = -math.Log(1 - math.Min(infant, 0.999))
	}
	return 1 - math.Exp(-hazard/DaysPerYear)
}

// AgeOn is someone's age in whole years on a day.
func AgeOn(born, day time.Time) int {
	age := day.Year() - born.Year()
	if day.Month() < born.Month() || (day.Month() == born.Month() && day.Day() < born.Day()) {
		age--
	}
	return age
}

// AddYears is the day years later, 28 February for 29 February in other years.
func AddYears(day time.Time, years int) time.Time {
	d := time.Date(day.Year()+years, day.Month(), day.Day(), 0, 0, 0, 0, time.UTC)
	if d.Day() != day.Day() {
		d = time.Date(day.Year()+years, day.Month(), 28, 0, 0, 0, 0, time.UTC)
	}
	return d
}

func hash(citizen int, salt string) uint64 {
	h := fnv.New64a()
	_, _ = h.Write([]byte(salt))
	var b [8]byte
	for i := range b {
		b[i] = byte(uint64(citizen) >> (8 * i))
	}
	_, _ = h.Write(b[:])
	return h.Sum64()
}

// Registers is whether someone registers to vote when they turn 18, decided once for each citizen, so it doesn't
// depend on which day asks.
func Registers(citizen int, probability float64) bool {
	return float64(hash(citizen, "registers")%1_000_000)/1_000_000 < probability
}

// RegistrationDelay is how many days after their 18th birthday someone registers, 0 to max.
func RegistrationDelay(citizen, max int) int {
	if max <= 0 {
		return 0
	}
	return int(hash(citizen, "delay") % uint64(max+1))
}

// Person is someone who could marry.
type Person struct {
	ID      int
	Born    time.Time
	Address int64
	Surname int
}

// Pairs matches women and men of similar ages, oldest with oldest, as many pairs as the shorter list.
func Pairs(women, men []Person) [][2]Person {
	w := append([]Person(nil), women...)
	m := append([]Person(nil), men...)
	sort.Slice(w, func(i, j int) bool { return w[i].Born.Before(w[j].Born) })
	sort.Slice(m, func(i, j int) bool { return m[i].Born.Before(m[j].Born) })
	n := min(len(w), len(m))
	pairs := make([][2]Person, n)
	for i := 0; i < n; i++ {
		pairs[i] = [2]Person{w[i], m[i]}
	}
	return pairs
}

// ImmigrantStatus is an immigrant's citizen status: naturalised 90% of the time, otherwise a foreign national, as
// db/synthetic.py's people born abroad.
func ImmigrantStatus(r *rand.Rand) string {
	if r.Float64() < 0.9 {
		return "N"
	}
	return "F"
}
