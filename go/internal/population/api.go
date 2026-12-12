package population

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/pc-dae-voters/voters/go/internal/votersapi"
)

// API records the day's events through the voters API as the simulator's user, population.mode api, so the
// simulation is a load test of the API's writes too, see docs/spec/elections.md section 10.5. The task's transaction
// then only reads, and keeps the sim_residents temporary table up to date, as the API commits each change itself.
type API struct {
	Session *votersapi.Session
	// Pool saves each event's progress in the task's sim_tasks.counts, outside the task's transaction, so a task
	// that's retried doesn't record again what the API already has
	Pool *pgxpool.Pool
	Log  *slog.Logger
}

// progress is what earlier attempts at the task recorded through the API.
func (a *API) progress(ctx context.Context, task int64) (map[string]int, error) {
	var body []byte
	if err := a.Pool.QueryRow(ctx, "SELECT counts FROM sim_tasks WHERE id = $1", task).Scan(&body); err != nil {
		if errors.Is(err, pgx.ErrNoRows) {
			return map[string]int{}, nil
		}
		return nil, err
	}
	done := map[string]int{}
	if len(body) > 0 {
		if err := json.Unmarshal(body, &done); err != nil {
			return map[string]int{}, nil
		}
	}
	return done, nil
}

// save records the task's progress.
func (a *API) save(ctx context.Context, task int64, counts map[string]int) error {
	body, err := json.Marshal(counts)
	if err != nil {
		return err
	}
	_, err = a.Pool.Exec(context.WithoutCancel(ctx), "UPDATE sim_tasks SET counts = $2 WHERE id = $1", task, body)
	return err
}

// left is how many of the k events to record, less those an earlier attempt at the task recorded through the API.
func (d *day) left(event string, k int) int {
	return max(k-d.done[event], 0)
}

// trim takes n off the quotas, the last first, e.g. the oldest ages' deaths.
func trim(quotas []int32, n int) {
	for i := len(quotas) - 1; i >= 0 && n > 0; i-- {
		take := min(int(quotas[i]), n)
		quotas[i] -= int32(take)
		n -= take
	}
}

// call calls the voters API, false if it refused the change, e.g. a 409 as someone else changed the record, which is
// skipped, an error if it failed otherwise, e.g. it couldn't be reached, which fails the task, to be retried.
func (d *day) call(ctx context.Context, name, method, path string, body, out any) (bool, error) {
	err := d.api.Session.Do(ctx, "population_"+name, method, path, body, out)
	status := votersapi.Status(err)
	switch {
	case err == nil:
		return true, nil
	case status >= 400 && status < 500:
		d.skipped++
		if d.skipErr == nil {
			d.skipErr = err
		}
		return false, nil
	default:
		return false, err
	}
}

// update is a GET of the record, changed, then a PUT, as a PUT sets all of a record's fields.
func (d *day) update(ctx context.Context, name, path string, change func(map[string]any)) (bool, error) {
	record := map[string]any{}
	if ok, err := d.call(ctx, name+"_get", http.MethodGet, path, nil, &record); !ok {
		return false, err
	}
	change(record)
	return d.call(ctx, name+"_update", http.MethodPut, path, record, nil)
}

// id is a JSON number as a path segment.
func id(v any) string {
	switch n := v.(type) {
	case float64:
		return strconv.FormatInt(int64(n), 10)
	case json.Number:
		return n.String()
	default:
		return fmt.Sprint(v)
	}
}

// nullable is nil for 0, a reference that's not set.
func nullable(n int) any {
	if n == 0 {
		return nil
	}
	return n
}

func dateOnly(t time.Time) string {
	return t.Format(time.DateOnly)
}

// addCitizen adds a citizen and their birth, returning the citizen's id, 0 if the API refused.
func (d *day) addCitizen(ctx context.Context, status string, firstName, surname int, gender string, born time.Time,
	place, father, mother int) (int, error) {
	var citizen struct {
		ID int `json:"id"`
	}
	ok, err := d.call(ctx, "citizen_create", http.MethodPost, "/api/citizens", map[string]any{
		"statusCode": status, "firstNameId": firstName, "surnameId": surname, "gender": gender}, &citizen)
	if !ok {
		return 0, err
	}
	ok, err = d.call(ctx, "birth_create", http.MethodPost, "/api/births", map[string]any{
		"citizenId": citizen.ID, "date": dateOnly(born), "firstNameId": firstName, "surnameId": surname, "gender": gender,
		"placeId": nullable(place), "fatherId": nullable(father), "motherId": nullable(mother)}, nil)
	if !ok {
		return 0, err
	}
	return citizen.ID, nil
}

// register registers the citizen at the address, false if the API refused.
func (d *day) register(ctx context.Context, citizen int, address int64) (bool, error) {
	return d.call(ctx, "voter_create", http.MethodPost, "/api/voters", map[string]any{
		"citizenId": citizen, "addressId": address, "openRegister": d.r.Float64() < 0.9, "registrationDate": dateOnly(d.date)}, nil)
}

// move moves a voter's registration to the address, today.
func (d *day) move(ctx context.Context, path string, address int64) (bool, error) {
	return d.update(ctx, "voter", path, func(v map[string]any) {
		v["addressId"], v["registrationDate"] = address, dateOnly(d.date)
	})
}

// marryAPI records the marriage; the wife takes her husband's surname, recorded as a citizen change, and moves in
// with him.
func (d *day) marryAPI(ctx context.Context, wife, husband Person, details []byte) (bool, error) {
	if ok, err := d.call(ctx, "marriage_create", http.MethodPost, "/api/marriages", map[string]any{
		"partner1Id": husband.ID, "partner2Id": wife.ID, "marriedDate": dateOnly(d.date)}, nil); !ok {
		return false, err
	}
	if wife.Surname != husband.Surname {
		path := "/api/citizens/" + strconv.Itoa(wife.ID)
		if ok, err := d.update(ctx, "citizen", path, func(c map[string]any) {
			// The surname's name would win over its id
			c["surnameId"] = husband.Surname
			delete(c, "surname")
		}); !ok {
			return true, err
		}
		if ok, err := d.call(ctx, "citizen_change_create", http.MethodPost, "/api/citizen-changes", map[string]any{
			"citizenId": wife.ID, "changeDate": dateOnly(d.date), "details": json.RawMessage(details)}, nil); !ok {
			return true, err
		}
	}
	if wife.Address != husband.Address {
		var voter map[string]any
		if ok, err := d.call(ctx, "voter_by_citizen", http.MethodGet, "/api/voters/citizen/"+strconv.Itoa(wife.ID), nil, &voter); !ok {
			return true, err
		}
		if _, err := d.move(ctx, "/api/voters/"+id(voter["id"]), husband.Address); err != nil {
			return true, err
		}
	}
	return true, nil
}
