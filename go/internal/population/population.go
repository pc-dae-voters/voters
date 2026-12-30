// Package population runs a range's daily life events, see docs/spec/elections.md section 10.5: deaths, births,
// registration at 18, marriages and divorces within the range (D15), moves, including to other ranges, and immigrants.
// It follows the loaders' rules in db/synthetic.py: a citizen's home is their voter registration's address, or a
// registered parent's for those not registered, e.g. children; wives take their husband's surname, recorded as a
// citizen change. Citizens in sim_excluded_citizens are never acted for.
package population

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math/rand/v2"
	"net/http"
	"strconv"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/pc-dae-voters/voters/go/internal/db"
	"github.com/pc-dae-voters/voters/go/internal/simconfig"
	"github.com/pc-dae-voters/voters/go/internal/worker"
)

// residents are the range's living citizens and their homes, for the task's transaction.
const residents = `
    CREATE TEMP TABLE sim_residents ON COMMIT DROP AS
    WITH reg AS (
        SELECT DISTINCT ON (v.citizen_id) v.citizen_id, v.address_id, ac.constituency_id
        FROM voters v JOIN address_constituencies ac ON ac.address_id = v.address_id
        WHERE ac.constituency_id = ANY($1)
        ORDER BY v.citizen_id, v.registration_date DESC, v.id DESC),
    unregistered AS (
        SELECT b.citizen_id, b.mother_id, b.father_id FROM births b
        WHERE b.citizen_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM voters v WHERE v.citizen_id = b.citizen_id)),
    kids AS (
        -- At their mother's home, or their father's
        SELECT DISTINCT ON (citizen_id) citizen_id, address_id, constituency_id FROM (
            SELECT u.citizen_id, r.address_id, r.constituency_id, 0 AS parent FROM unregistered u JOIN reg r ON r.citizen_id = u.mother_id
            UNION ALL
            SELECT u.citizen_id, r.address_id, r.constituency_id, 1 FROM unregistered u JOIN reg r ON r.citizen_id = u.father_id) p
        ORDER BY citizen_id, parent)
    SELECT r.citizen_id, r.address_id::bigint AS address_id, r.constituency_id, r.registered, c.gender, cs.code AS status,
           c.surname_id, (SELECT min(b.date) FROM births b WHERE b.citizen_id = c.id) AS born
    FROM (SELECT *, true AS registered FROM reg UNION ALL SELECT *, false FROM kids) r
    JOIN citizen c ON c.id = r.citizen_id AND (c.died IS NULL OR c.died > $2)
    LEFT JOIN citizen_status cs ON cs.id = c.status_id
    WHERE NOT EXISTS (SELECT 1 FROM sim_excluded_citizens x WHERE x.citizen_id = c.id)`

// married are the residents' current marriages: not divorced and both partners alive.
const married = `
    SELECT m.id, m.partner1_id, m.partner2_id FROM marriages m
    JOIN citizen a ON a.id = m.partner1_id AND (a.died IS NULL OR a.died > $1)
    JOIN citizen b ON b.id = m.partner2_id AND (b.died IS NULL OR b.died > $1)
    WHERE m.divorced_date IS NULL OR m.divorced_date > $1`

// Step is the daily task's population step, recording the events through the voters API if api isn't nil and
// population.mode is api, the default, otherwise in the database.
func Step(api *API) worker.Step {
	return worker.Step{Name: "population", Run: func(ctx context.Context, tx pgx.Tx, t *worker.Task, counts worker.Counts) error {
		immigrants := 0
		if n, ok := t.Params["immigrants"].(float64); ok {
			immigrants = int(n)
		}
		r := rand.New(rand.NewPCG(uint64(t.Date.Unix()), uint64(t.Shard)))
		through := api
		if t.Config.String("population.mode", "api") != "api" {
			through = nil
		}
		return Run(ctx, tx, r, t.Date, t.Constituencies, t.Config, immigrants, counts, through, t.ID)
	}}
}

type day struct {
	tx             pgx.Tx
	r              *rand.Rand
	date           time.Time
	constituencies []int
	cfg            simconfig.Config
	counts         worker.Counts
	// api records the events, nil to record them in the database
	api *API
	// done is what earlier attempts at the task recorded through the API
	done map[string]int
	// skipped are the changes the API refused, skipErr the first refusal
	skipped int
	skipErr error
}

// Run runs the day's events in the constituencies, the task's, through the API if it's not nil.
func Run(ctx context.Context, tx pgx.Tx, r *rand.Rand, date time.Time, constituencies []int, cfg simconfig.Config,
	immigrants int, counts worker.Counts, api *API, task int64) error {
	if len(constituencies) == 0 {
		return nil
	}
	d := &day{tx: tx, r: r, date: date, constituencies: constituencies, cfg: cfg, counts: counts, api: api,
		done: map[string]int{}}
	if api != nil {
		done, err := api.progress(ctx, task)
		if err != nil {
			return fmt.Errorf("progress: %w", err)
		}
		// They happened, so they're the task's too
		d.done = done
		for k, n := range done {
			counts[k] += n
		}
		defer func() {
			if d.skipped > 0 {
				api.Log.WarnContext(ctx, "the voters API refused population changes", "date", date.Format(time.DateOnly),
					"skipped", d.skipped, "error", d.skipErr.Error())
			}
		}()
	}
	// Postgres's random() follows the task's seed, so a day's events can be repeated
	if _, err := db.Run(ctx, tx, "SELECT setseed($1)", r.Float64()*2-1); err != nil {
		return err
	}
	if _, err := db.Run(ctx, tx, residents, constituencies, date); err != nil {
		return fmt.Errorf("residents: %w", err)
	}
	for _, event := range []struct {
		name string
		run  func(context.Context) error
	}{
		{"deaths", d.deaths}, {"births", d.births}, {"registrations", d.registrations}, {"marriages", d.marriages},
		{"divorces", d.divorces}, {"moves", d.moves}, {"immigrants", func(ctx context.Context) error { return d.immigrants(ctx, immigrants) }},
	} {
		err := event.run(ctx)
		if api != nil {
			if serr := api.save(ctx, task, counts); serr != nil && err == nil {
				err = fmt.Errorf("save the progress: %w", serr)
			}
		}
		if err != nil {
			return fmt.Errorf("%s: %w", event.name, err)
		}
	}
	return nil
}

func (d *day) count(ctx context.Context, sql string, args ...any) (int64, error) {
	var n int64
	err := d.tx.QueryRow(ctx, sql, args...).Scan(&n)
	return n, err
}

func (d *day) deaths(ctx context.Context) error {
	rows, err := d.tx.Query(ctx, `
        SELECT date_part('year', age($1::date, born))::int, count(*) FROM sim_residents WHERE born IS NOT NULL GROUP BY 1`,
		d.date)
	if err != nil {
		return err
	}
	a, b, infant := d.cfg.Float("deaths.gompertzA", 0.00003), d.cfg.Float("deaths.gompertzB", 0.1), d.cfg.Float("deaths.infant", 0.004)
	var ages, quotas []int32
	for rows.Next() {
		var age int
		var n int64
		if err := rows.Scan(&age, &n); err != nil {
			rows.Close()
			return err
		}
		if k := Draw(d.r, float64(n)*Mortality(age, a, b, infant)); k > 0 {
			ages, quotas = append(ages, int32(age)), append(quotas, int32(k))
		}
	}
	rows.Close()
	if err := rows.Err(); err != nil {
		return err
	}
	if len(ages) == 0 {
		return nil
	}
	// The quotas' residents, at random
	const dying = `
            SELECT y.citizen_id FROM (
                SELECT citizen_id, date_part('year', age($1::date, born))::int AS age,
                       row_number() OVER (PARTITION BY date_part('year', age($1::date, born)) ORDER BY random()) AS rn
                FROM sim_residents WHERE born IS NOT NULL) y
            JOIN unnest($2::int[], $3::int[]) q(age, n) ON q.age = y.age
            WHERE y.rn <= q.n`
	var died []int32
	if d.api == nil {
		rows, err = d.tx.Query(ctx, `UPDATE citizen SET died = $1 WHERE id IN (`+dying+`) RETURNING id`, d.date, ages, quotas)
		if err != nil {
			return err
		}
		if died, err = pgx.CollectRows(rows, pgx.RowTo[int32]); err != nil {
			return err
		}
	} else {
		trim(quotas, d.done["deaths"])
		rows, err = d.tx.Query(ctx, dying, d.date, ages, quotas)
		if err != nil {
			return err
		}
		ids, err := pgx.CollectRows(rows, pgx.RowTo[int32])
		if err != nil {
			return err
		}
		for _, id := range ids {
			ok, err := d.call(ctx, "death", http.MethodPut,
				fmt.Sprintf("/api/citizens/%d/deceased?deathDate=%s", id, dateOnly(d.date)), nil, nil)
			if err != nil {
				return err
			}
			if ok {
				died = append(died, id)
				d.counts["deaths"]++
			}
		}
	}
	if _, err := db.Run(ctx, d.tx, "DELETE FROM sim_residents WHERE citizen_id = ANY($1)", died); err != nil {
		return err
	}
	if d.api == nil {
		d.counts["deaths"] += len(died)
	}
	return nil
}

func (d *day) births(ctx context.Context) error {
	n, err := d.count(ctx, "SELECT count(*) FROM sim_residents")
	if err != nil {
		return err
	}
	k := d.left("births", Draw(d.r, Daily(n, d.cfg.Float("births.perThousand", 10))))
	if k == 0 {
		return nil
	}
	// Mothers aged 18 to 45, married ones first, the father their husband
	rows, err := d.tx.Query(ctx, `
        SELECT r.citizen_id, r.address_id, r.constituency_id, r.surname_id, COALESCE(h.id, 0), COALESCE(h.surname_id, r.surname_id),
               COALESCE((SELECT a.place_id FROM addresses a WHERE a.id = r.address_id), 0)
        FROM sim_residents r
        LEFT JOIN LATERAL (
            SELECT c.id, c.surname_id FROM (`+married+`) m JOIN citizen c ON c.id = m.partner1_id
            WHERE m.partner2_id = r.citizen_id LIMIT 1) h ON true
        WHERE r.gender = 'F' AND r.born BETWEEN $1::date - INTERVAL '45 years' AND $1::date - INTERVAL '18 years'
        ORDER BY h.id IS NULL, random() LIMIT $2`, d.date, k)
	if err != nil {
		return err
	}
	type mother struct {
		id, constituency, surname, father, childSurname, place int
		address                                                int64
	}
	mothers, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (mother, error) {
		var m mother
		return m, row.Scan(&m.id, &m.address, &m.constituency, &m.surname, &m.father, &m.childSurname, &m.place)
	})
	if err != nil {
		return err
	}
	for _, m := range mothers {
		gender := "F"
		if d.r.IntN(2) == 0 {
			gender = "M"
		}
		var child int
		if d.api != nil {
			var firstName int
			if err := d.tx.QueryRow(ctx, "SELECT id FROM first_names WHERE gender = $1 ORDER BY random() LIMIT 1", gender).
				Scan(&firstName); err != nil {
				return err
			}
			child, err = d.addCitizen(ctx, "B", firstName, m.childSurname, gender, d.date, m.place, m.father, m.id)
			if err != nil {
				return err
			}
			if child == 0 {
				continue
			}
			d.counts["births"]++
		} else {
			err := d.tx.QueryRow(ctx, `
            INSERT INTO citizen (status_id, surname_id, first_name_id, gender)
            VALUES ((SELECT id FROM citizen_status WHERE code = 'B'), $1,
                    (SELECT id FROM first_names WHERE gender = $2 ORDER BY random() LIMIT 1), $2)
            RETURNING id`, m.childSurname, gender).Scan(&child)
			if err != nil {
				return err
			}
			if _, err := db.Run(ctx, d.tx, `
            INSERT INTO births (citizen_id, surname_id, first_name_id, gender, date, birth_date, place_id, father_id, mother_id)
            SELECT c.id, c.surname_id, c.first_name_id, c.gender, $2, $2, NULLIF($3, 0), NULLIF($4, 0), $5
            FROM citizen c WHERE c.id = $1`, child, d.date, m.place, m.father, m.id); err != nil {
				return err
			}
			d.counts["births"]++
		}
		if _, err := db.Run(ctx, d.tx, `
            INSERT INTO sim_residents (citizen_id, address_id, constituency_id, registered, gender, status, surname_id, born)
            VALUES ($1, $2, $3, false, $4, 'B', $5, $6)`, child, m.address, m.constituency, gender, m.childSurname, d.date); err != nil {
			return err
		}
	}
	return nil
}

func (d *day) registrations(ctx context.Context) error {
	maxDelay := d.cfg.Int("registration.maxDelayDays", 30)
	probability := d.cfg.Float("registration.at18Probability", 0.9)
	rows, err := d.tx.Query(ctx, `
        SELECT citizen_id, address_id, born FROM sim_residents
        WHERE NOT registered AND status IN ('B', 'N')
          AND born <= $1::date - INTERVAL '18 years' AND born > $1::date - INTERVAL '18 years' - $2 * INTERVAL '1 day' - INTERVAL '1 day'`,
		d.date, maxDelay)
	if err != nil {
		return err
	}
	type adult struct {
		id      int
		address int64
		born    time.Time
	}
	adults, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (adult, error) {
		var a adult
		return a, row.Scan(&a.id, &a.address, &a.born)
	})
	if err != nil {
		return err
	}
	n := 0
	for _, a := range adults {
		if !Registers(a.id, probability) || AddYears(a.born, 18).AddDate(0, 0, RegistrationDelay(a.id, maxDelay)).After(d.date) {
			continue
		}
		if d.api != nil {
			ok, err := d.register(ctx, a.id, a.address)
			if err != nil {
				return err
			}
			if !ok {
				continue
			}
		} else if _, err := db.Run(ctx, d.tx, `
            INSERT INTO voters (citizen_id, address_id, open_register, registration_date) VALUES ($1, $2, $3, $4)`,
			a.id, a.address, d.r.Float64() < 0.9, d.date); err != nil {
			return err
		}
		// Retried tasks register those not yet registered, so there's nothing to take off for earlier attempts
		if _, err := db.Run(ctx, d.tx, "UPDATE sim_residents SET registered = true WHERE citizen_id = $1", a.id); err != nil {
			return err
		}
		n++
	}
	d.counts["registrations"] += n
	return nil
}

// singles are the registered adults of a gender who aren't married.
func (d *day) singles(ctx context.Context, gender string, limit int) ([]Person, error) {
	rows, err := d.tx.Query(ctx, `
        SELECT r.citizen_id, r.born, r.address_id, r.surname_id FROM sim_residents r
        WHERE r.registered AND r.gender = $2 AND r.born <= $1::date - INTERVAL '18 years'
          AND NOT EXISTS (SELECT 1 FROM (`+married+`) m WHERE r.citizen_id IN (m.partner1_id, m.partner2_id))
        ORDER BY random() LIMIT $3`, d.date, gender, limit)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(row pgx.CollectableRow) (Person, error) {
		var p Person
		return p, row.Scan(&p.ID, &p.Born, &p.Address, &p.Surname)
	})
}

func (d *day) marriages(ctx context.Context) error {
	adults, err := d.count(ctx, "SELECT count(*) FROM sim_residents WHERE registered AND born <= $1::date - INTERVAL '18 years'", d.date)
	if err != nil {
		return err
	}
	k := d.left("marriages", Draw(d.r, Daily(adults, d.cfg.Float("marriages.perThousandAdults", 4))))
	if k == 0 {
		return nil
	}
	women, err := d.singles(ctx, "F", k)
	if err != nil {
		return err
	}
	men, err := d.singles(ctx, "M", k)
	if err != nil {
		return err
	}
	pairs := Pairs(women, men)
	for _, p := range pairs {
		wife, husband := p[0], p[1]
		details, _ := json.Marshal(map[string]any{"change_type": "name_change", "reason": "marriage",
			"old_values": map[string]int{"surname_id": wife.Surname}, "new_values": map[string]int{"surname_id": husband.Surname},
			"marriage_partner_id": husband.ID, "marriage_date": d.date.Format(time.DateOnly), "source": "simulator"})
		if d.api != nil {
			ok, err := d.marryAPI(ctx, wife, husband, details)
			if ok {
				d.counts["marriages"]++
			}
			if err != nil {
				return err
			}
			if !ok {
				continue
			}
		} else if err := d.marry(ctx, wife, husband, details); err != nil {
			return err
		}
		if _, err := db.Run(ctx, d.tx, `
            UPDATE sim_residents SET surname_id = $1, address_id = $2,
                constituency_id = (SELECT constituency_id FROM sim_residents WHERE citizen_id = $3)
            WHERE citizen_id = $4`, husband.Surname, husband.Address, husband.ID, wife.ID); err != nil {
			return err
		}
	}
	if d.api == nil {
		d.counts["marriages"] += len(pairs)
	}
	return nil
}

// marry records the marriage in the database; the wife takes her husband's surname, recorded as a citizen change,
// and moves in with him.
func (d *day) marry(ctx context.Context, wife, husband Person, details []byte) error {
	if _, err := db.Run(ctx, d.tx, "INSERT INTO marriages (partner1_id, partner2_id, married_date) VALUES ($1, $2, $3)",
		husband.ID, wife.ID, d.date); err != nil {
		return err
	}
	if wife.Surname != husband.Surname {
		if _, err := db.Run(ctx, d.tx, "UPDATE citizen SET surname_id = $1 WHERE id = $2", husband.Surname, wife.ID); err != nil {
			return err
		}
		if _, err := db.Run(ctx, d.tx, "INSERT INTO citizen_changes (citizen_id, change_date, details) VALUES ($1, $2, $3)",
			wife.ID, d.date, details); err != nil {
			return err
		}
	}
	// The wife moves in with her husband, her children with her
	if wife.Address != husband.Address {
		if _, err := db.Run(ctx, d.tx, "UPDATE voters SET address_id = $1, registration_date = $2 WHERE citizen_id = $3",
			husband.Address, d.date, wife.ID); err != nil {
			return err
		}
	}
	return nil
}

func (d *day) divorces(ctx context.Context) error {
	n, err := d.count(ctx, `SELECT count(*) FROM (`+married+`) m JOIN sim_residents r ON r.citizen_id = m.partner1_id`, d.date)
	if err != nil {
		return err
	}
	k := d.left("divorces", Draw(d.r, Daily(n, d.cfg.Float("divorces.perThousandMarriages", 8))))
	if k == 0 {
		return nil
	}
	divorcing := `
            SELECT m.id FROM (` + married + `) m JOIN sim_residents r ON r.citizen_id = m.partner1_id
            WHERE EXISTS (SELECT 1 FROM sim_residents w WHERE w.citizen_id = m.partner2_id)
            ORDER BY random() LIMIT $2`
	if d.api == nil {
		changed, err := db.Run(ctx, d.tx, `UPDATE marriages SET divorced_date = $1 WHERE id IN (`+divorcing+`)`, d.date, k)
		if err != nil {
			return err
		}
		d.counts["divorces"] += int(changed)
		return nil
	}
	rows, err := d.tx.Query(ctx, divorcing, d.date, k)
	if err != nil {
		return err
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int])
	if err != nil {
		return err
	}
	for _, id := range ids {
		ok, err := d.update(ctx, "marriage", "/api/marriages/"+strconv.Itoa(id), func(m map[string]any) {
			m["divorcedDate"] = dateOnly(d.date)
		})
		if err != nil {
			return err
		}
		if ok {
			d.counts["divorces"]++
		}
	}
	return nil
}

// emptyAddress is an address in the constituency with no one registered at it, or any of its addresses if they're
// all lived in, 0 if it has none.
func (d *day) emptyAddress(ctx context.Context, constituency int, not int64) (int64, error) {
	var id int64
	err := d.tx.QueryRow(ctx, `
        SELECT ac.address_id FROM address_constituencies ac
        WHERE ac.constituency_id = $1 AND ac.address_id <> $2
        ORDER BY EXISTS (SELECT 1 FROM voters v WHERE v.address_id = ac.address_id), random() LIMIT 1`, constituency, not).Scan(&id)
	if errors.Is(err, pgx.ErrNoRows) {
		return 0, nil
	}
	return id, err
}

func (d *day) moves(ctx context.Context) error {
	n, err := d.count(ctx, "SELECT count(DISTINCT address_id) FROM sim_residents WHERE registered")
	if err != nil {
		return err
	}
	k := d.left("moves", Draw(d.r, Daily(n, d.cfg.Float("moves.perThousandHouseholds", 90))))
	if k == 0 {
		return nil
	}
	otherShare := d.cfg.Float("moves.otherConstituencyShare", 0.3)
	// Households where no one is excluded from the simulator, whose people are all residents
	rows, err := d.tx.Query(ctx, `
        SELECT h.address_id, h.constituency_id FROM (
            SELECT DISTINCT address_id, constituency_id FROM sim_residents WHERE registered) h
        WHERE NOT EXISTS (SELECT 1 FROM voters v JOIN sim_excluded_citizens x ON x.citizen_id = v.citizen_id
                          WHERE v.address_id = h.address_id)
        ORDER BY random() LIMIT $1`, k)
	if err != nil {
		return err
	}
	type household struct {
		address      int64
		constituency int
	}
	households, err := pgx.CollectRows(rows, func(row pgx.CollectableRow) (household, error) {
		var h household
		return h, row.Scan(&h.address, &h.constituency)
	})
	if err != nil {
		return err
	}
	moved, movers := 0, 0
	for _, h := range households {
		to := h.constituency
		if d.r.Float64() < otherShare {
			if err := d.tx.QueryRow(ctx, "SELECT id FROM constituencies ORDER BY random() LIMIT 1").Scan(&to); err != nil {
				return err
			}
		}
		address, err := d.emptyAddress(ctx, to, h.address)
		if err != nil {
			return err
		}
		if address == 0 {
			continue
		}
		var n int64
		if d.api != nil {
			if n, err = d.moveAPI(ctx, h.address, address); err != nil {
				return err
			}
			if n == 0 {
				continue
			}
		} else if n, err = db.Run(ctx, d.tx, `
            UPDATE voters SET address_id = $1, registration_date = $2
            WHERE address_id = $3 AND citizen_id IN (SELECT citizen_id FROM sim_residents WHERE registered)`, address, d.date, h.address); err != nil {
			return err
		}
		// Their children move with them; anyone who left the range drops out of today's events
		if _, err := db.Run(ctx, d.tx, `
            UPDATE sim_residents SET address_id = $1, constituency_id = $2 WHERE address_id = $3`, address, to, h.address); err != nil {
			return err
		}
		moved++
		movers += int(n)
		if d.api != nil {
			d.counts["moves"]++
			d.counts["movers"] += int(n)
		}
	}
	if _, err := db.Run(ctx, d.tx, "DELETE FROM sim_residents WHERE NOT constituency_id = ANY($1)", d.constituencies); err != nil {
		return err
	}
	if d.api == nil {
		d.counts["moves"] += moved
		d.counts["movers"] += movers
	}
	return nil
}

// moveAPI moves the household's registered residents to the address through the API, one voter at a time,
// returning how many moved.
func (d *day) moveAPI(ctx context.Context, from, to int64) (int64, error) {
	rows, err := d.tx.Query(ctx, `
        SELECT v.id FROM voters v
        WHERE v.address_id = $1 AND v.citizen_id IN (SELECT citizen_id FROM sim_residents WHERE registered)`, from)
	if err != nil {
		return 0, err
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
	if err != nil {
		return 0, err
	}
	var n int64
	for _, id := range ids {
		ok, err := d.move(ctx, "/api/voters/"+strconv.FormatInt(id, 10), to)
		if err != nil {
			return n, err
		}
		if ok {
			n++
		}
	}
	return n, nil
}

func (d *day) immigrants(ctx context.Context, n int) error {
	n = d.left("immigrants", n)
	added := 0
	for i := 0; i < n; i++ {
		constituency := d.constituencies[d.r.IntN(len(d.constituencies))]
		address, err := d.emptyAddress(ctx, constituency, 0)
		if err != nil {
			return err
		}
		if address == 0 {
			continue
		}
		gender := "F"
		if d.r.IntN(2) == 0 {
			gender = "M"
		}
		// Aged 18 to 60
		born := AddYears(d.date, -(18+d.r.IntN(43))).AddDate(0, 0, -d.r.IntN(365))
		if d.api != nil {
			ok, err := d.immigrantAPI(ctx, ImmigrantStatus(d.r), gender, born, address)
			if err != nil {
				return err
			}
			if ok {
				d.counts["immigrants"]++
			}
			continue
		}
		var citizen int
		err = d.tx.QueryRow(ctx, `
            INSERT INTO citizen (status_id, surname_id, first_name_id, gender)
            VALUES ((SELECT id FROM citizen_status WHERE code = $1), (SELECT id FROM surnames ORDER BY random() LIMIT 1),
                    (SELECT id FROM first_names WHERE gender = $2 ORDER BY random() LIMIT 1), $2)
            RETURNING id`, ImmigrantStatus(d.r), gender).Scan(&citizen)
		if err != nil {
			return err
		}
		// Born abroad
		if _, err := db.Run(ctx, d.tx, `
            INSERT INTO births (citizen_id, surname_id, first_name_id, gender, date, birth_date, place_id)
            SELECT c.id, c.surname_id, c.first_name_id, c.gender, $2, $2,
                   (SELECT p.id FROM places p LEFT JOIN countries k ON k.id = p.country_id
                    ORDER BY k.name = 'United Kingdom', random() LIMIT 1)
            FROM citizen c WHERE c.id = $1`, citizen, born); err != nil {
			return err
		}
		if _, err := db.Run(ctx, d.tx, `
            INSERT INTO voters (citizen_id, address_id, open_register, registration_date) VALUES ($1, $2, $3, $4)`,
			citizen, address, d.r.Float64() < 0.9, d.date); err != nil {
			return err
		}
		added++
	}
	d.counts["immigrants"] += added
	return nil
}

// immigrantAPI adds an immigrant, born abroad, registered at the address, through the API.
func (d *day) immigrantAPI(ctx context.Context, status, gender string, born time.Time, address int64) (bool, error) {
	var firstName, surname, place int
	if err := d.tx.QueryRow(ctx, `
        SELECT (SELECT id FROM first_names WHERE gender = $1 ORDER BY random() LIMIT 1),
               (SELECT id FROM surnames ORDER BY random() LIMIT 1),
               COALESCE((SELECT p.id FROM places p LEFT JOIN countries k ON k.id = p.country_id
                         ORDER BY k.name = 'United Kingdom', random() LIMIT 1), 0)`, gender).Scan(&firstName, &surname, &place); err != nil {
		return false, err
	}
	citizen, err := d.addCitizen(ctx, status, firstName, surname, gender, born, place, 0, 0)
	if err != nil || citizen == 0 {
		return false, err
	}
	return d.register(ctx, citizen, address)
}
