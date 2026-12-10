package forecast

import (
	"context"
	"encoding/json"
	"fmt"
	"sort"
	"time"

	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
)

// Speaker's seat isn't counted for the government
const Speaker = "SPK"

// Member is a seat's member, as voters-api's MemberDto, so the chamber drawing can show a projection.
type Member struct {
	ConstituencyID int    `json:"constituencyId"`
	Constituency   string `json:"constituency"`
	CitizenID      int    `json:"citizenId,omitempty"`
	Name           string `json:"name"`
	PartyCode      string `json:"partyCode"`
	PartyName      string `json:"partyName"`
	PartyColour    string `json:"partyColour"`
	ElectedOn      string `json:"electedOn,omitempty"`
	ByElection     bool   `json:"byElection"`
	Projected      bool   `json:"projected,omitempty"`
}

// Vacancy is a vacant seat, as voters-api's SeatVacancyDto.
type Vacancy struct {
	ConstituencyID int    `json:"constituencyId"`
	Constituency   string `json:"constituency"`
	PartyCode      string `json:"partyCode,omitempty"`
}

// PartySeats are a party's projected seats, the change from today and its share of the contested votes.
type PartySeats struct {
	Code     string   `json:"code"`
	Name     string   `json:"name"`
	Colour   string   `json:"colour"`
	Abstains bool     `json:"abstains"`
	Seats    int      `json:"seats"`
	Change   int      `json:"change"`
	Share    *float64 `json:"share,omitempty"`
}

// ContestProjection is a contest's projected winner.
type ContestProjection struct {
	ConstituencyID int     `json:"constituencyId"`
	Constituency   string  `json:"constituency"`
	Winner         string  `json:"winner"`
	WinnerName     string  `json:"winnerName"`
	Margin         float64 `json:"margin"`
	Turnout        float64 `json:"turnout"`
	Previous       string  `json:"previous"`
}

// Projection is the parliament after an election, as voters-api's ParliamentDto, with each contest's projection.
type Projection struct {
	ElectionID      int                 `json:"electionId"`
	AsOf            string              `json:"asOf"`
	Seats           int                 `json:"seats"`
	MajorityNeeded  int                 `json:"majorityNeeded"`
	Government      string              `json:"government"`
	Hung            bool                `json:"hung"`
	WorkingMajority int                 `json:"workingMajority"`
	Vacant          int                 `json:"vacant"`
	Parties         []PartySeats        `json:"parties"`
	Members         []Member            `json:"members"`
	Vacancies       []Vacancy           `json:"vacancies"`
	Contests        []ContestProjection `json:"contests"`
}

type partyInfo struct {
	name, colour string
	abstains     bool
}

// Project projects an election's seats from forecast settings, the saved ones if raw is empty, see
// /internal/projection.
func Project(ctx context.Context, q db.Querier, electionID int, raw json.RawMessage) (*Projection, error) {
	e, err := LoadElection(ctx, q, electionID)
	if err != nil {
		return nil, err
	}
	var s Settings
	if len(raw) == 0 {
		s, err = LoadSettings(ctx, q, electionID)
	} else {
		s, err = Parse(raw)
	}
	if err != nil {
		return nil, err
	}
	cfg, err := simconfig.Load(ctx, q)
	if err != nil {
		return nil, err
	}
	in, err := Load(ctx, q, e, cfg)
	if err != nil {
		return nil, err
	}
	parties, err := loadParties(ctx, q)
	if err != nil {
		return nil, err
	}
	var today time.Time
	if err := q.QueryRow(ctx, "SELECT sim_today()").Scan(&today); err != nil {
		return nil, err
	}
	members, vacancies, err := seatsOn(ctx, q, today)
	if err != nil {
		return nil, err
	}
	return project(e, in, s, parties, members, vacancies), nil
}

// project replaces the contested seats' members with the forecast winners.
func project(e Election, in *Inputs, s Settings, parties map[string]partyInfo, members []Member, vacancies []Vacancy) *Projection {
	p := &Projection{ElectionID: e.ID, AsOf: e.Date.Format(time.DateOnly), Contests: []ContestProjection{}}
	before := map[string]int{}
	seats := map[int]Member{}
	for _, m := range members {
		before[m.PartyCode]++
		seats[m.ConstituencyID] = m
	}
	vacant := map[int]Vacancy{}
	for _, v := range vacancies {
		vacant[v.ConstituencyID] = v
	}

	votes, total := map[string]float64{}, 0.0
	for i := range in.Contests {
		c := &in.Contests[i]
		r := Forecast(in, c, s)
		previous := "Vacant"
		if m, ok := seats[c.ConstituencyID]; ok {
			previous = m.PartyName
		}
		cp := ContestProjection{ConstituencyID: c.ConstituencyID, Constituency: c.Constituency, Winner: r.Winner,
			Margin: r.Margin, Turnout: r.Turnout, Previous: previous}
		weight := r.Turnout * float64(max(c.Voters, 1))
		for party, share := range r.Parties {
			votes[party] += share * weight
		}
		total += weight
		if r.Winner == "" {
			// No baseline and no candidates: the seat stays as it is
			cp.WinnerName = "Unknown"
			p.Contests = append(p.Contests, cp)
			continue
		}
		info := info(parties, r.Winner)
		name := ""
		for _, cand := range c.Candidates {
			if cand.Party == r.Winner {
				name = cand.Name
				break
			}
		}
		cp.WinnerName = info.name
		if name != "" {
			cp.WinnerName = name + " (" + info.name + ")"
		}
		p.Contests = append(p.Contests, cp)
		seats[c.ConstituencyID] = Member{ConstituencyID: c.ConstituencyID, Constituency: c.Constituency, Name: name,
			PartyCode: r.Winner, PartyName: info.name, PartyColour: info.colour, ElectedOn: p.AsOf,
			ByElection: e.Type == "BY_ELECTION", Projected: true}
		delete(vacant, c.ConstituencyID)
	}
	sort.Slice(p.Contests, func(i, j int) bool { return p.Contests[i].Constituency < p.Contests[j].Constituency })

	now := map[string]int{}
	for _, m := range seats {
		now[m.PartyCode]++
		p.Members = append(p.Members, m)
	}
	sort.Slice(p.Members, func(i, j int) bool { return p.Members[i].Constituency < p.Members[j].Constituency })
	p.Vacancies = []Vacancy{}
	for _, v := range vacant {
		p.Vacancies = append(p.Vacancies, v)
	}
	sort.Slice(p.Vacancies, func(i, j int) bool { return p.Vacancies[i].Constituency < p.Vacancies[j].Constituency })

	p.Seats = len(p.Members) + len(p.Vacancies)
	p.Vacant = len(p.Vacancies)
	p.MajorityNeeded = p.Seats/2 + 1
	abstainers := 0
	for code, n := range now {
		if parties[code].abstains {
			abstainers += n
		}
		if code == Speaker {
			continue
		}
		if p.Government == "" || n > now[p.Government] || (n == now[p.Government] && code < p.Government) {
			p.Government = code
		}
	}
	gov := now[p.Government]
	p.Hung = gov < p.MajorityNeeded
	p.WorkingMajority = gov - (p.Seats - now[Speaker] - abstainers - p.Vacant - gov)

	codes := map[string]bool{}
	for c := range now {
		codes[c] = true
	}
	for c := range before {
		codes[c] = true
	}
	for c := range votes {
		codes[c] = true
	}
	for code := range codes {
		info := info(parties, code)
		ps := PartySeats{Code: code, Name: info.name, Colour: info.colour, Abstains: info.abstains, Seats: now[code],
			Change: now[code] - before[code]}
		if total > 0 {
			if v, ok := votes[code]; ok {
				share := v / total
				ps.Share = &share
			}
		}
		p.Parties = append(p.Parties, ps)
	}
	sort.Slice(p.Parties, func(i, j int) bool {
		a, b := p.Parties[i], p.Parties[j]
		if a.Seats != b.Seats {
			return a.Seats > b.Seats
		}
		return a.Name < b.Name
	})
	return p
}

func info(parties map[string]partyInfo, code string) partyInfo {
	if p, ok := parties[code]; ok {
		return p
	}
	return partyInfo{name: code, colour: "#999999"}
}

func loadParties(ctx context.Context, q db.Querier) (map[string]partyInfo, error) {
	rows, err := q.Query(ctx, "SELECT code, name, colour, abstains FROM parties")
	if err != nil {
		return nil, fmt.Errorf("parties: %w", err)
	}
	defer rows.Close()
	out := map[string]partyInfo{}
	for rows.Next() {
		var code string
		var p partyInfo
		if err := rows.Scan(&code, &p.name, &p.colour, &p.abstains); err != nil {
			return nil, err
		}
		out[code] = p
	}
	return out, rows.Err()
}

// seatsOn are the members and vacant seats on a date, as voters-api's ElectionData.
func seatsOn(ctx context.Context, q db.Querier, d time.Time) ([]Member, []Vacancy, error) {
	rows, err := q.Query(ctx, `
        SELECT m.constituency_id, k.name, COALESCE(m.citizen_id, 0),
               TRIM(COALESCE(fn.name, '') || ' ' || COALESCE(sn.name, '')),
               m.party_code, p.name, p.colour, m.election_date, e.type = 'BY_ELECTION'
        FROM members_on($1) m
        JOIN constituencies k ON k.id = m.constituency_id
        JOIN elections e ON e.id = m.election_id
        JOIN parties p ON p.code = m.party_code
        LEFT JOIN citizen c ON c.id = m.citizen_id
        LEFT JOIN first_names fn ON fn.id = c.first_name_id
        LEFT JOIN surnames sn ON sn.id = c.surname_id`, d)
	if err != nil {
		return nil, nil, fmt.Errorf("members: %w", err)
	}
	var members []Member
	for rows.Next() {
		var m Member
		var elected time.Time
		if err := rows.Scan(&m.ConstituencyID, &m.Constituency, &m.CitizenID, &m.Name, &m.PartyCode, &m.PartyName,
			&m.PartyColour, &elected, &m.ByElection); err != nil {
			rows.Close()
			return nil, nil, err
		}
		m.ElectedOn = elected.Format(time.DateOnly)
		members = append(members, m)
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return nil, nil, err
	}
	rows, err = q.Query(ctx, `
        SELECT v.constituency_id, k.name, COALESCE(v.party_code, '')
        FROM vacancies v JOIN constituencies k ON k.id = v.constituency_id
        WHERE v.vacated_on <= $1 AND (v.filled_on IS NULL OR v.filled_on > $1)`, d)
	if err != nil {
		return nil, nil, fmt.Errorf("vacancies: %w", err)
	}
	defer rows.Close()
	var vacancies []Vacancy
	for rows.Next() {
		var v Vacancy
		if err := rows.Scan(&v.ConstituencyID, &v.Constituency, &v.PartyCode); err != nil {
			return nil, nil, err
		}
		vacancies = append(vacancies, v)
	}
	return members, vacancies, rows.Err()
}
