package votersmcp

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"

	"github.com/modelcontextprotocol/go-sdk/mcp"
)

// The tools' inputs. Optional fields are omitempty, so they're not required in the input schema.

type noInput struct{}

type pageInput struct {
	Page  int `json:"page,omitempty" jsonschema:"the page of results, from 0"`
	Limit int `json:"limit,omitempty" jsonschema:"the most rows to return, default 20, at most 50"`
}

type parliamentInput struct {
	Date      string `json:"date,omitempty" jsonschema:"the date, YYYY-MM-DD, on the simulator's clock, today by default"`
	CompareTo *int   `json:"compareTo,omitempty" jsonschema:"the election id to show each party's change since, by default the latest general election"`
	PartyCode string `json:"partyCode,omitempty" jsonschema:"a party's code, e.g. LAB, to list its members; the members are left out otherwise"`
}

type historyInput struct {
	From string `json:"from,omitempty" jsonschema:"the first date, YYYY-MM-DD"`
	To   string `json:"to,omitempty" jsonschema:"the last date, YYYY-MM-DD"`
}

type electionsInput struct {
	Q              string `json:"q,omitempty" jsonschema:"part of the election's name"`
	Type           string `json:"type,omitempty" jsonschema:"NATIONAL or BY_ELECTION"`
	Status         string `json:"status,omitempty" jsonschema:"the election's status, e.g. SCHEDULED, OPEN, CLOSED or DECLARED"`
	From           string `json:"from,omitempty" jsonschema:"elections on or after this date, YYYY-MM-DD"`
	To             string `json:"to,omitempty" jsonschema:"elections on or before this date, YYYY-MM-DD"`
	ConstituencyID *int   `json:"constituencyId,omitempty" jsonschema:"elections with a contest in this constituency"`
	pageInput
}

type contestInput struct {
	ElectionID     int    `json:"electionId" jsonschema:"the election's id, see the elections tool"`
	ConstituencyID *int   `json:"constituencyId,omitempty" jsonschema:"the constituency's id"`
	Constituency   string `json:"constituency,omitempty" jsonschema:"part of the constituency's name, if its id isn't known"`
	pageInput
}

type candidatesInput struct {
	ContestID      *int   `json:"contestId,omitempty" jsonschema:"the contest's id"`
	ElectionID     *int   `json:"electionId,omitempty" jsonschema:"the election's id"`
	ConstituencyID *int   `json:"constituencyId,omitempty" jsonschema:"the constituency's id"`
	CitizenID      *int   `json:"citizenId,omitempty" jsonschema:"the candidate's citizen id"`
	PartyCode      string `json:"partyCode,omitempty" jsonschema:"the party's code, e.g. CON"`
	pageInput
}

type postcodeInput struct {
	Postcode string `json:"postcode" jsonschema:"a postcode, e.g. SW1A 1AA, or its start, e.g. SW1A"`
	pageInput
}

type constituencyInput struct {
	ID        *int   `json:"id,omitempty" jsonschema:"the constituency's id, for one constituency with its member or vacancy"`
	Q         string `json:"q,omitempty" jsonschema:"part of the constituency's name or code"`
	Nation    string `json:"nation,omitempty" jsonschema:"the nation, e.g. England, Scotland, Wales or Northern Ireland"`
	Region    string `json:"region,omitempty" jsonschema:"the region"`
	PartyCode string `json:"partyCode,omitempty" jsonschema:"the sitting member's party's code"`
	Vacant    *bool  `json:"vacant,omitempty" jsonschema:"true for the vacant seats only"`
	pageInput
}

type citizenInput struct {
	ID         *int   `json:"id,omitempty" jsonschema:"the citizen's id, for one citizen"`
	Q          string `json:"q,omitempty" jsonschema:"words in the citizen's name"`
	FirstName  string `json:"firstName,omitempty" jsonschema:"the first name, exactly"`
	Surname    string `json:"surname,omitempty" jsonschema:"the surname, exactly"`
	Gender     string `json:"gender,omitempty" jsonschema:"M or F"`
	StatusCode string `json:"statusCode,omitempty" jsonschema:"the citizen's status code"`
	Alive      *bool  `json:"alive,omitempty" jsonschema:"true for living citizens, false for those who have died"`
	pageInput
}

type citizenHistoryInput struct {
	CitizenID int `json:"citizenId" jsonschema:"the citizen's id, see find_citizen"`
	pageInput
}

type electionInput struct {
	ElectionID int `json:"electionId" jsonschema:"the election's id, see the elections tool"`
}

type projectionInput struct {
	ElectionID int            `json:"electionId" jsonschema:"the election's id, see the elections tool"`
	Settings   map[string]any `json:"settings,omitempty" jsonschema:"forecast settings to project, as the forecast tool shows them, e.g. {\"turnout\": 0.62, \"shares\": {\"LAB\": 0.4, \"CON\": 0.3}}; by default the election's saved forecast"`
}

// pageCall is a paged list call to voters-api.
func pageCall(path string, params url.Values, p pageInput) call {
	return call{api: "voters-api", path: query(path, paging(params, p.Page, p.Limit)), paged: true}
}

// dropMembers leaves a parliament's members out, or only the party's, as the 650 members would fill a result.
func dropMembers(partyCode string) func(any) any {
	return func(v any) any {
		p, ok := v.(map[string]any)
		if !ok {
			return v
		}
		members, _ := p["members"].([]any)
		delete(p, "members")
		if partyCode == "" {
			return p
		}
		var theirs []any
		for _, m := range members {
			if mm, ok := m.(map[string]any); ok && strings.EqualFold(fmt.Sprint(mm["partyCode"]), partyCode) {
				theirs = append(theirs, m)
			}
		}
		p["members"] = theirs
		return p
	}
}

func (s *Server) addTools(server *mcp.Server) {
	add := func(t *mcp.Tool) *mcp.Tool {
		t.Description += dataNote
		t.Annotations = readOnly(t.Title)
		return t
	}

	mcp.AddTool(server, add(&mcp.Tool{Name: "statistics", Title: "Register statistics",
		Description: "Row counts of the voter register's tables, the voters on the open register, and the living citizens by gender."}),
		run(s, "statistics", func(context.Context, *mcp.CallToolRequest, noInput) (call, error) {
			return call{api: "voters-api", path: "/api/statistics"}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "parliament", Title: "Parliament",
		Description: "The House of Commons on a date: seats by party and the change since an election, the government, " +
			"majority and vacancies. Give partyCode to list that party's members."}),
		run(s, "parliament", func(_ context.Context, _ *mcp.CallToolRequest, in parliamentInput) (call, error) {
			if err := date("date", in.Date); err != nil {
				return call{}, err
			}
			return call{api: "voters-api", path: query("/api/parliament", url.Values{"date": {in.Date}, "compareTo": {itoa(in.CompareTo)}}),
				shape: dropMembers(in.PartyCode)}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "parliament_history", Title: "Parliament history",
		Description: "The seats by party at each declaration and vacancy between two dates, the latest 100 if there are more."}),
		run(s, "parliament_history", func(_ context.Context, _ *mcp.CallToolRequest, in historyInput) (call, error) {
			if err := errors.Join(date("from", in.From), date("to", in.To)); err != nil {
				return call{}, err
			}
			return call{api: "voters-api", path: query("/api/parliament/history", url.Values{"from": {in.From}, "to": {in.To}}), latest: true}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "elections", Title: "Elections",
		Description: "General elections and by-elections, latest first, with their dates, status and number of contests."}),
		run(s, "elections", func(_ context.Context, _ *mcp.CallToolRequest, in electionsInput) (call, error) {
			if err := errors.Join(date("from", in.From), date("to", in.To)); err != nil {
				return call{}, err
			}
			return pageCall("/api/elections", url.Values{"q": {in.Q}, "type": {in.Type}, "status": {in.Status},
				"from": {in.From}, "to": {in.To}, "constituencyId": {itoa(in.ConstituencyID)}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "contest_result", Title: "Contest result",
		Description: "An election's contest in a constituency, with its candidates and, once declared, their votes, " +
			"shares, the turnout and majority. Without a constituency, a page of the election's contests."}),
		run(s, "contest_result", func(_ context.Context, _ *mcp.CallToolRequest, in contestInput) (call, error) {
			if in.ElectionID <= 0 {
				return call{}, errors.New("electionId is required, see the elections tool")
			}
			return pageCall("/api/contests", url.Values{"electionId": {strconv.Itoa(in.ElectionID)},
				"constituencyId": {itoa(in.ConstituencyID)}, "constituency": {in.Constituency}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "candidates", Title: "Candidates",
		Description: "Candidates, by contest, election, constituency, party or citizen, latest election first."}),
		run(s, "candidates", func(_ context.Context, _ *mcp.CallToolRequest, in candidatesInput) (call, error) {
			return pageCall("/api/candidates", url.Values{"contestId": {itoa(in.ContestID)}, "electionId": {itoa(in.ElectionID)},
				"constituencyId": {itoa(in.ConstituencyID)}, "citizenId": {itoa(in.CitizenID)}, "partyCode": {in.PartyCode}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "constituency_for_postcode", Title: "Constituency for a postcode",
		Description: "The constituency of a postcode, or of the postcodes that start with what's given."}),
		run(s, "constituency_for_postcode", func(_ context.Context, _ *mcp.CallToolRequest, in postcodeInput) (call, error) {
			if strings.TrimSpace(in.Postcode) == "" {
				return call{}, errors.New("postcode is required")
			}
			return pageCall("/api/postcodes", url.Values{"q": {strings.TrimSpace(in.Postcode)}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "constituency", Title: "Constituencies",
		Description: "A constituency, by id, with its sitting member or vacancy, or a page of them, by name, nation, " +
			"region, the member's party, or the vacant seats."}),
		run(s, "constituency", func(_ context.Context, _ *mcp.CallToolRequest, in constituencyInput) (call, error) {
			if in.ID != nil {
				return call{api: "voters-api", path: "/api/constituencies/" + strconv.Itoa(*in.ID)}, nil
			}
			return pageCall("/api/constituencies", url.Values{"q": {in.Q}, "nation": {in.Nation}, "region": {in.Region},
				"partyCode": {in.PartyCode}, "vacant": {boolp(in.Vacant)}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "find_citizen", Title: "Find citizens",
		Description: "A citizen, by id, or a page of citizens by name, gender, status, or whether they're alive, only " +
			"those the signed in user may see."}),
		run(s, "find_citizen", func(_ context.Context, _ *mcp.CallToolRequest, in citizenInput) (call, error) {
			if in.ID != nil {
				return call{api: "voters-api", path: "/api/citizens/" + strconv.Itoa(*in.ID)}, nil
			}
			return pageCall("/api/citizens", url.Values{"q": {in.Q}, "firstName": {in.FirstName}, "surname": {in.Surname},
				"gender": {in.Gender}, "statusCode": {in.StatusCode}, "alive": {boolp(in.Alive)}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "citizen_history", Title: "Citizen history",
		Description: "The changes to a citizen's record, e.g. moves, marriages and name changes, if the signed in user may see them."}),
		run(s, "citizen_history", func(_ context.Context, _ *mcp.CallToolRequest, in citizenHistoryInput) (call, error) {
			if in.CitizenID <= 0 {
				return call{}, errors.New("citizenId is required, see find_citizen")
			}
			return pageCall("/api/citizen-changes", url.Values{"citizenId": {strconv.Itoa(in.CitizenID)}}, in.pageInput), nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "sim_clock", Title: "Simulator clock",
		Description: "The simulator's virtual clock: the simulated date and time, its rate, whether it's paused, and the last day processed."}),
		run(s, "sim_clock", func(context.Context, *mcp.CallToolRequest, noInput) (call, error) {
			return call{api: "sim-api", path: "/api/simulator/clock"}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "sim_events", Title: "Simulator events",
		Description: "The simulated population's daily totals, e.g. births, deaths, marriages and moves, between two " +
			"dates, by default the last 90 simulated days, the latest 100 days if there are more."}),
		run(s, "sim_events", func(_ context.Context, _ *mcp.CallToolRequest, in historyInput) (call, error) {
			if err := errors.Join(date("from", in.From), date("to", in.To)); err != nil {
				return call{}, err
			}
			return call{api: "sim-api", path: query("/api/simulator/events", url.Values{"from": {in.From}, "to": {in.To}}), latest: true}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "sim_config", Title: "Simulator settings",
		Description: "The simulator's settings, e.g. the population's rates and the worker count."}),
		run(s, "sim_config", func(context.Context, *mcp.CallToolRequest, noInput) (call, error) {
			return call{api: "sim-api", path: "/api/simulator/config"}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "sim_workers", Title: "Simulator workers",
		Description: "The simulation's manager and workers: how many, how far behind the clock, and any failed daily tasks."}),
		run(s, "sim_workers", func(context.Context, *mcp.CallToolRequest, noInput) (call, error) {
			return call{api: "sim-api", path: "/api/simulator/workers"}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "forecast", Title: "Election forecast",
		Description: "An election's forecast in the simulator: the turnout, the parties' shares and the model the " +
			"simulated voters vote by, and whether it's locked for polling day."}),
		run(s, "forecast", func(_ context.Context, _ *mcp.CallToolRequest, in electionInput) (call, error) {
			if in.ElectionID <= 0 {
				return call{}, errors.New("electionId is required, see the elections tool")
			}
			return call{api: "sim-api", path: "/api/simulator/elections/" + strconv.Itoa(in.ElectionID) + "/forecast"}, nil
		}))

	mcp.AddTool(server, add(&mcp.Tool{Name: "projection", Title: "Seat projection",
		Description: "The seats each party would win with forecast settings, a what-if that saves and changes nothing. " +
			"Without settings it projects the election's saved forecast."}),
		run(s, "projection", func(ctx context.Context, req *mcp.CallToolRequest, in projectionInput) (call, error) {
			if in.ElectionID <= 0 {
				return call{}, errors.New("electionId is required, see the elections tool")
			}
			path := "/api/simulator/elections/" + strconv.Itoa(in.ElectionID)
			var settings any = in.Settings
			if len(in.Settings) == 0 {
				var f struct {
					Settings map[string]any `json:"settings"`
				}
				if err := s.SimAPI.Call(ctx, http.MethodGet, path+"/forecast", token(ctx, req), nil, &f); err != nil {
					return call{}, apiError("sim-api", err)
				}
				if len(f.Settings) == 0 {
					return call{}, errors.New("the election has no saved forecast, give settings")
				}
				settings = f.Settings
			}
			return call{api: "sim-api", method: http.MethodPost, path: path + "/projection", body: settings}, nil
		}))
}
