package forecast

import (
	"math"
	"math/rand/v2"
	"testing"
	"time"
)

func f(v float64) *float64 { return &v }

func near(t *testing.T, name string, got, want float64) {
	t.Helper()
	if math.Abs(got-want) > 1e-9 {
		t.Errorf("%s = %.6f, want %.6f", name, got, want)
	}
}

func inputs() *Inputs {
	return &Inputs{
		ElectionID: 7,
		National: map[string]map[string]float64{
			GB:         {"CON": 0.25, "LAB": 0.35, "LD": 0.12, "SNP": 0.03},
			"Scotland": {"SNP": 0.30, "LAB": 0.35},
		},
		Defaults: Defaults{Turnout: 0.6, Spoilt: 0.003},
		Contests: []Contest{
			{ID: 1, ConstituencyID: 10, Nation: "England", Base: map[string]float64{"CON": 0.4, "LAB": 0.4, "LD": 0.2}, BaseSpoilt: 0.01,
				Candidates: []Candidate{{ID: 100, Party: "CON"}, {ID: 101, Party: "LAB"}, {ID: 102, Party: "LD"}, {ID: 103, Party: Invalid}}},
			{ID: 2, ConstituencyID: 20, Nation: "Scotland", Base: map[string]float64{"SNP": 0.5, "LAB": 0.5}},
			{ID: 3, ConstituencyID: 30, Nation: NorthernIreland, Base: map[string]float64{"DUP": 0.6, "SF": 0.4}},
		},
	}
}

func TestBaselineUnchanged(t *testing.T) {
	in := inputs()
	r := Forecast(in, &in.Contests[0], Settings{})
	near(t, "CON", r.Parties["CON"], 0.4)
	near(t, "LD", r.Parties["LD"], 0.2)
	near(t, "turnout", r.Turnout, 0.6)
	near(t, "spoilt", r.Spoilt, 0.01)
	near(t, "INVALID candidate", r.Candidates[103], 0.01)
	near(t, "CON candidate", r.Candidates[100], 0.99*0.4)
	if r.Winner != "CON" || r.Margin != 0 {
		// A tie goes to the first party by code
		t.Errorf("winner %s by %f, want CON by 0", r.Winner, r.Margin)
	}
}

func TestProportional(t *testing.T) {
	in := inputs()
	s := Settings{Shares: map[string]map[string]float64{GB: {"CON": 0.20, "LAB": 0.42}}, LocalNoise: f(0)}
	r := Forecast(in, &in.Contests[0], s)
	// CON 0.4 × 0.20/0.25 = 0.32, LAB 0.4 × 0.42/0.35 = 0.48, LD 0.2, total 1.0
	near(t, "CON", r.Parties["CON"], 0.32)
	near(t, "LAB", r.Parties["LAB"], 0.48)
	near(t, "LD", r.Parties["LD"], 0.20)
	if r.Winner != "LAB" {
		t.Errorf("winner %s, want LAB", r.Winner)
	}
	near(t, "margin", r.Margin, 0.16)
}

func TestUniform(t *testing.T) {
	in := inputs()
	s := Settings{Model: "UNIFORM", Shares: map[string]map[string]float64{GB: {"CON": 0.20, "LD": 0.22}}, LocalNoise: f(0)}
	r := Forecast(in, &in.Contests[0], s)
	// CON 0.4 − 0.05 = 0.35, LD 0.2 + 0.10 = 0.30, LAB 0.4: total 1.05
	near(t, "CON", r.Parties["CON"], 0.35/1.05)
	near(t, "LD", r.Parties["LD"], 0.30/1.05)
	near(t, "LAB", r.Parties["LAB"], 0.40/1.05)
}

func TestUniformClampsAtZero(t *testing.T) {
	in := inputs()
	in.Contests[0].Base["LD"] = 0.05
	// LD 0.05 + (0 − 0.12) is negative
	s := Settings{Model: "UNIFORM", Shares: map[string]map[string]float64{GB: {"LD": 0.0}}, LocalNoise: f(0)}
	r := Forecast(in, &in.Contests[0], s)
	near(t, "LD", r.Parties["LD"], 0)
	near(t, "CON", r.Parties["CON"], 0.5)
}

func TestNationOverride(t *testing.T) {
	in := inputs()
	s := Settings{Shares: map[string]map[string]float64{GB: {"SNP": 0.06}, "Scotland": {"SNP": 0.45}}, LocalNoise: f(0)}
	r := Forecast(in, &in.Contests[1], s)
	// Scotland's override is against Scotland's baseline: 0.5 × 0.45/0.30 = 0.75, LAB 0.5
	near(t, "SNP", r.Parties["SNP"], 0.75/1.25)
}

func TestNorthernIrelandKeepsBaseline(t *testing.T) {
	in := inputs()
	s := Settings{Shares: map[string]map[string]float64{GB: {"DUP": 0.9}}, LocalNoise: f(0)}
	r := Forecast(in, &in.Contests[2], s)
	near(t, "DUP", r.Parties["DUP"], 0.6)
	s.Shares[NorthernIreland] = map[string]float64{"SF": 0.8}
	r = Forecast(in, &in.Contests[2], s)
	// No national baseline for SF in Northern Ireland: kept as it is
	near(t, "SF", r.Parties["SF"], 0.4)
}

func TestStandingParties(t *testing.T) {
	in := inputs()
	c := in.Contests[0]
	c.Candidates = []Candidate{{ID: 1, Party: "CON"}, {ID: 2, Party: "GREEN"}, {ID: 3, Party: "IND"}, {ID: 4, Party: "IND"}, {ID: 5, Party: Invalid}}
	s := Settings{LocalNoise: f(0), Shares: map[string]map[string]float64{GB: {Other: 0.1}}}
	r := Forecast(in, &c, s)
	// LAB and LD drop out; GREEN and IND share OTHER's 0.1; CON 0.4: total 0.5
	near(t, "CON", r.Parties["CON"], 0.8)
	near(t, "GREEN", r.Parties["GREEN"], 0.1)
	near(t, "IND", r.Parties["IND"], 0.1)
	if _, ok := r.Parties["LAB"]; ok {
		t.Error("LAB isn't standing")
	}
	// The two independents split their party's share
	near(t, "IND candidate", r.Candidates[3], 0.99*0.05)
	near(t, "ballots", r.Candidates[1]+r.Candidates[2]+r.Candidates[3]+r.Candidates[4]+r.Candidates[5], 1)
}

func TestNewPartyWithTarget(t *testing.T) {
	in := inputs()
	c := in.Contests[0]
	c.Candidates = append(c.Candidates, Candidate{ID: 104, Party: "RUK"}, Candidate{ID: 105, Party: "GREEN"})
	s := Settings{LocalNoise: f(0), Shares: map[string]map[string]float64{GB: {"RUK": 0.2, Other: 0.04}}}
	r := Forecast(in, &c, s)
	// CON 0.4, LAB 0.4, LD 0.2, RUK at its target 0.2, GREEN all of OTHER's 0.04: total 1.24
	near(t, "RUK", r.Parties["RUK"], 0.2/1.24)
	near(t, "GREEN", r.Parties["GREEN"], 0.04/1.24)
}

func TestNoBaseline(t *testing.T) {
	in := inputs()
	c := Contest{ID: 9, ConstituencyID: 90, Nation: "Wales", Candidates: []Candidate{{ID: 1, Party: "PC"}, {ID: 2, Party: "LAB"}}}
	r := Forecast(in, &c, Settings{})
	near(t, "PC", r.Parties["PC"], 0.5)
	near(t, "spoilt", r.Spoilt, 0.003)
}

func TestTurnout(t *testing.T) {
	in := inputs()
	s := Settings{Turnout: f(0.7), TurnoutByConstituency: map[string]float64{"20": 0.5}}
	near(t, "national", Forecast(in, &in.Contests[0], s).Turnout, 0.7)
	near(t, "constituency", Forecast(in, &in.Contests[1], s).Turnout, 0.5)
}

func TestNoiseIsSeeded(t *testing.T) {
	in := inputs()
	s := Settings{LocalNoise: f(0.05)}
	a := Forecast(in, &in.Contests[0], s)
	b := Forecast(in, &in.Contests[0], s)
	for p := range a.Parties {
		near(t, p, a.Parties[p], b.Parties[p])
	}
	if a.Parties["CON"] == 0.4 {
		t.Error("no local swing")
	}
	total := 0.0
	for _, v := range a.Parties {
		total += v
	}
	near(t, "total", total, 1)
}

func TestChoose(t *testing.T) {
	r := rand.New(rand.NewPCG(1, 2))
	res := Result{Candidates: map[int]float64{1: 0.7, 2: 0.2, 3: 0.1}}
	counts := map[int]int{}
	for range 100000 {
		counts[Choose(r, res)]++
	}
	for id, want := range res.Candidates {
		got := float64(counts[id]) / 100000
		if math.Abs(got-want) > 0.01 {
			t.Errorf("candidate %d chosen %.3f, want %.3f", id, got, want)
		}
	}
	if Choose(r, Result{}) != 0 {
		t.Error("no candidates")
	}
}

func TestParse(t *testing.T) {
	s, err := Parse([]byte(`{"turnout":0.62,"model":"UNIFORM","shares":{"GB":{"CON":0.2},"Northern Ireland":null}}`))
	if err != nil || *s.Turnout != 0.62 || s.Shares[GB]["CON"] != 0.2 {
		t.Fatalf("parse: %+v %v", s, err)
	}
	if _, err := Parse([]byte(`{"model":"SWINGY"}`)); err == nil {
		t.Error("bad model accepted")
	}
	if s, err := Parse(nil); err != nil || s.Turnout != nil {
		t.Error("empty settings")
	}
}

func TestProject(t *testing.T) {
	in := inputs()
	e := Election{ID: 7, Date: time.Date(2027, 2, 4, 0, 0, 0, 0, time.UTC), Type: "NATIONAL"}
	parties := map[string]partyInfo{"CON": {name: "Conservative"}, "LAB": {name: "Labour"}, Speaker: {name: "Speaker"}}
	members := []Member{
		{ConstituencyID: 10, Constituency: "A", PartyCode: "CON"},
		{ConstituencyID: 20, Constituency: "B", PartyCode: "SNP"},
		{ConstituencyID: 40, Constituency: "D", PartyCode: "LAB"},
		{ConstituencyID: 50, Constituency: "E", PartyCode: Speaker},
	}
	vacancies := []Vacancy{{ConstituencyID: 30, Constituency: "C"}}
	s := Settings{Shares: map[string]map[string]float64{GB: {"CON": 0.20, "LAB": 0.42}}, LocalNoise: f(0)}
	p := project(e, in, s, parties, members, vacancies)
	if p.Seats != 5 || p.Vacant != 0 || len(p.Contests) != 3 {
		t.Fatalf("seats %d vacant %d contests %d", p.Seats, p.Vacant, len(p.Contests))
	}
	seats := map[string]PartySeats{}
	for _, ps := range p.Parties {
		seats[ps.Code] = ps
	}
	// A and B go LAB (in B, LAB 0.5 × 1.2 = 0.6 beats SNP 0.5), C is won by DUP
	if seats["LAB"].Seats != 3 || seats["LAB"].Change != 2 || seats["CON"].Change != -1 || seats["DUP"].Seats != 1 {
		t.Errorf("seats %+v", seats)
	}
	if p.Government != "LAB" || p.Hung || p.MajorityNeeded != 3 {
		t.Errorf("government %s hung %v majority %d", p.Government, p.Hung, p.MajorityNeeded)
	}
	// LAB 3, against DUP 1, the Speaker not counted
	if p.WorkingMajority != 2 {
		t.Errorf("working majority %d", p.WorkingMajority)
	}
}
