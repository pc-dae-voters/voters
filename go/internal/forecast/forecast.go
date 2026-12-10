// Package forecast is the election forecast model, see docs/spec/elections.md section 10.7, like Electoral Calculus's
// user-defined poll. Each constituency's vote shares start from its latest declared result, change by the national
// targets, UNIFORM (adding the change) or PROPORTIONAL (multiplying by target ÷ baseline), with nation overrides, get a
// random local swing, and are limited to the parties standing. The same code projects seats for the simulator UI and
// draws the simulated voters' choices on polling day, and the swing is seeded by the election and constituency, so the
// projection is what the voting aims at.
package forecast

import (
	"encoding/json"
	"fmt"
	"math"
	"math/rand/v2"
	"sort"
	"strconv"
)

const (
	// GB is the Great Britain region: England, Scotland and Wales
	GB = "GB"
	// NorthernIreland keeps its baseline unless it's given shares
	NorthernIreland = "Northern Ireland"
	// Other is the share split among candidates of parties with no baseline
	Other = "OTHER"
	// Invalid is the spoilt ballots' candidate
	Invalid = "INVALID"
	// DefaultNewParty is a new party's share when there's no OTHER target
	DefaultNewParty = 0.02
)

// Settings are an election's forecast, sim_election_settings.settings.
type Settings struct {
	Turnout               *float64                      `json:"turnout,omitempty"`
	TurnoutByConstituency map[string]float64            `json:"turnoutByConstituency,omitempty"`
	Model                 string                        `json:"model,omitempty"`
	Shares                map[string]map[string]float64 `json:"shares,omitempty"`
	LocalNoise            *float64                      `json:"localNoise,omitempty"`
}

// Parse reads settings, empty for none.
func Parse(raw []byte) (Settings, error) {
	var s Settings
	if len(raw) == 0 || string(raw) == "null" {
		return s, nil
	}
	if err := json.Unmarshal(raw, &s); err != nil {
		return s, fmt.Errorf("forecast settings: %w", err)
	}
	if s.Model != "" && s.Model != "UNIFORM" && s.Model != "PROPORTIONAL" {
		return s, fmt.Errorf("model must be UNIFORM or PROPORTIONAL")
	}
	return s, nil
}

// Defaults are the simulator's settings used when a forecast doesn't say.
type Defaults struct {
	Turnout float64 // voting.defaultTurnout
	Spoilt  float64 // voting.spoiltShare
	Noise   float64 // voting.localNoise
}

// Candidate is a candidate standing in a contest.
type Candidate struct {
	ID      int    `json:"id"`
	Party   string `json:"party"`
	Name    string `json:"name,omitempty"`
	Citizen int    `json:"citizen,omitempty"`
}

// Contest is a constituency's contest and its baseline.
type Contest struct {
	ID             int                `json:"id"`
	ConstituencyID int                `json:"constituencyId"`
	Constituency   string             `json:"constituency"`
	Nation         string             `json:"nation"`
	Voters         int64              `json:"voters"`
	Candidates     []Candidate        `json:"candidates"`
	Base           map[string]float64 `json:"base"`       // the latest declared result's shares of the valid votes, by party
	BaseSpoilt     float64            `json:"baseSpoilt"` // its spoilt ballots' share of all ballots
	PrevWinner     string             `json:"prevWinner,omitempty"`
}

// Inputs are an election's contests and the national baselines.
type Inputs struct {
	ElectionID int                           `json:"electionId"`
	Contests   []Contest                     `json:"contests"`
	National   map[string]map[string]float64 `json:"national"` // the latest general election's shares, by region (GB and each nation) and party
	Defaults   Defaults                      `json:"defaults"`
}

// Result is a contest's forecast.
type Result struct {
	ContestID      int
	ConstituencyID int
	Turnout        float64
	Spoilt         float64
	Parties        map[string]float64 // shares of the valid votes, by party
	Candidates     map[int]float64    // shares of all ballots, by candidate, the INVALID candidate's the spoilt share
	Winner         string
	Margin         float64
}

// Region is a nation's region for national targets, "" for Northern Ireland, which only takes its own.
func Region(nation string) string {
	if nation == NorthernIreland {
		return ""
	}
	return GB
}

// target is a party's target share in the nation and the region it came from, a nation's override first.
func target(s Settings, nation, party string) (float64, string, bool) {
	if byParty, ok := s.Shares[nation]; ok {
		if t, ok := byParty[party]; ok {
			return t, nation, true
		}
	}
	if r := Region(nation); r != "" {
		if t, ok := s.Shares[r][party]; ok {
			return t, r, true
		}
	}
	return 0, "", false
}

// Forecast is a contest's shares, turnout and winner under the settings.
func Forecast(in *Inputs, c *Contest, s Settings) Result {
	res := Result{ContestID: c.ID, ConstituencyID: c.ConstituencyID, Parties: map[string]float64{}, Candidates: map[int]float64{}}

	// 1 and 2: the baseline, changed by each party's target
	shares := map[string]float64{}
	for p, b := range c.Base {
		if p == Invalid {
			continue
		}
		shares[p] = b
	}
	model := s.Model
	if model == "" {
		model = "PROPORTIONAL"
	}
	parties := keys(shares)
	for _, byParty := range s.Shares {
		for p := range byParty {
			if p != Other && !contains(parties, p) {
				parties = append(parties, p)
			}
		}
	}
	sort.Strings(parties)
	for _, p := range parties {
		t, region, ok := target(s, c.Nation, p)
		if !ok {
			continue
		}
		base := shares[p]
		national := in.National[region][p]
		switch {
		case model == "UNIFORM":
			shares[p] = base + (t - national)
		case national > 0:
			shares[p] = base * t / national
		case base == 0:
			// A party new to the region stands where it's already standing with its target
			shares[p] = 0
		default:
			shares[p] = base
		}
	}

	// 3: clamp, the local swing
	noise := in.Defaults.Noise
	if s.LocalNoise != nil {
		noise = *s.LocalNoise
	}
	r := rand.New(rand.NewPCG(uint64(in.ElectionID), uint64(c.ConstituencyID)))
	parties = keys(shares)
	sort.Strings(parties)
	for _, p := range parties {
		v := math.Max(shares[p], 0)
		if v > 0 && noise > 0 {
			v = math.Max(v+(r.Float64()*2-1)*noise, 0.0001)
		}
		shares[p] = v
	}

	// 4: the parties standing, new ones sharing OTHER
	standing := map[string][]int{}
	for _, cand := range c.Candidates {
		if cand.Party != Invalid {
			standing[cand.Party] = append(standing[cand.Party], cand.ID)
		}
	}
	if len(standing) > 0 {
		var newParties []string
		targeted := map[string]float64{}
		for p := range standing {
			if c.Base[p] > 0 {
				// A party clamped to zero keeps its zero
				continue
			}
			if t, region, ok := target(s, c.Nation, p); ok && in.National[region][p] <= 0 {
				// A new party with a target stands at its target
				targeted[p] = t
				continue
			}
			newParties = append(newParties, p)
		}
		other := DefaultNewParty * float64(len(newParties))
		if t, _, ok := target(s, c.Nation, Other); ok {
			other = t
		}
		for p := range shares {
			if _, ok := standing[p]; !ok {
				delete(shares, p)
			}
		}
		for _, p := range newParties {
			shares[p] = other / float64(len(newParties))
		}
		for p, t := range targeted {
			shares[p] = t
		}
	}
	normalise(shares)
	res.Parties = shares

	// 5: spoilt ballots first, then the candidates' shares
	res.Spoilt = in.Defaults.Spoilt
	if c.BaseSpoilt > 0 {
		res.Spoilt = c.BaseSpoilt
	}
	for _, cand := range c.Candidates {
		if cand.Party == Invalid {
			res.Candidates[cand.ID] = res.Spoilt
		} else if ids := standing[cand.Party]; len(ids) > 0 {
			res.Candidates[cand.ID] = (1 - res.Spoilt) * shares[cand.Party] / float64(len(ids))
		}
	}

	res.Turnout = in.Defaults.Turnout
	if s.Turnout != nil {
		res.Turnout = *s.Turnout
	}
	if t, ok := s.TurnoutByConstituency[strconv.Itoa(c.ConstituencyID)]; ok {
		res.Turnout = t
	}

	first, second := "", ""
	for _, p := range sortedByShare(shares) {
		if first == "" {
			first = p
		} else if second == "" {
			second = p
		}
	}
	res.Winner = first
	if first != "" {
		res.Margin = shares[first] - shares[second]
	}
	return res
}

// Choose draws a candidate from a contest's shares of all ballots, for a simulated voter.
func Choose(r *rand.Rand, res Result) int {
	ids := make([]int, 0, len(res.Candidates))
	for id := range res.Candidates {
		ids = append(ids, id)
	}
	sort.Ints(ids)
	total := 0.0
	for _, id := range ids {
		total += res.Candidates[id]
	}
	x := r.Float64() * total
	for _, id := range ids {
		x -= res.Candidates[id]
		if x < 0 {
			return id
		}
	}
	if len(ids) == 0 {
		return 0
	}
	return ids[len(ids)-1]
}

func normalise(shares map[string]float64) {
	total := 0.0
	for _, v := range shares {
		total += v
	}
	if total <= 0 {
		return
	}
	for p, v := range shares {
		shares[p] = v / total
	}
}

func sortedByShare(shares map[string]float64) []string {
	parties := keys(shares)
	sort.Slice(parties, func(i, j int) bool {
		if shares[parties[i]] != shares[parties[j]] {
			return shares[parties[i]] > shares[parties[j]]
		}
		return parties[i] < parties[j]
	})
	return parties
}

func keys(m map[string]float64) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	return out
}

func contains(list []string, s string) bool {
	for _, x := range list {
		if x == s {
			return true
		}
	}
	return false
}
