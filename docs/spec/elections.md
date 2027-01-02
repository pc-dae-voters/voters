CONFIDENTIALITY: INTERNAL  
STATUS: DRAFT - UNDER REVIEW BY HUMANS

# Parliamentary elections and the simulator: specification

This specification covers the enhancements requested in [design.md](design.md):

- parliamentary elections and the 2024 results;
- sitting MPs, vacancies and by-elections;
- the parliament and its chamber screen;
- voting;
- a virtual clock, and a simulator that manages the population and casts votes.

The work is sequenced in [elections-plan.md](elections-plan.md).

It builds on the existing schema (`db/*.sql`), loaders (`db/load-*.py`), the API's access control ([access-control.md](access-control.md)) and the web UI (`voters-api/src/main/resources/static`).

## 1. Decisions

### 1.1 Agreed

| # | Decision |
|---|---|
| D1 | design.md's `Elections` table is split into `elections` (the event: date, type, status) and `contests` (one per constituency per election, with the winner). |
| D2 | The ballot is secret. `ballot_papers` records that someone voted, and `votes` records what was voted, with no link between them. |
| D3 | The results' combined `All other candidates` is split into `IND` candidates so every constituency's published majority is reproduced. |
| D4 | Citizens with status `B` (British) or `N` (naturalised) may vote and stand; status `F` (foreign national) may not. |
| D5 | Every signed-in user can read parties, elections, contests, candidates and the parliament. |
| D6 | While an election is open, the clock runs no faster than a configurable polling-day rate (default one day an hour). |
| D7 | Simulated voters vote throughout polling day: more before work and in the evening. The simulation admin sets the turnout and each party's national vote share for an election before polling day, as on Electoral Calculus's user-defined poll page, and sees the projected seats (section 10). Test people never have votes cast for them. |
| D8 | A new codebase, separate from `voters-api`. The **election manager** is Go, backend only with no API, as one StatefulSet replica. The **simulator** is a React (JavaScript) UI, a Java API server that manages the configuration, and a Go simulation manager (singleton) with a configurable number of workers, each working on a range of constituencies, following the manager and worker pattern of `observability/synthetic/prober`. See sections 9 and 10. |
| D9 | Invented `BT` postcodes for Northern Ireland, and invented addresses where constituencies need them. Both are marked `invented`. |
| D10 | MPs' real names are used, with invented dates of birth and addresses. The data is only reachable from this MacBook. |
| D11 | Candidates' voter records, including their address, are visible to everyone who can read their constituency, as candidates' names and addresses are public in reality. |
| — | `constituencies` does not get a `gss_code` column. The results loader matches the GSS codes through `parl_constituencies_2025.csv` (section 6.2). |
| — | A vacancy is recorded, and a by-election called automatically, when a sitting MP dies. An admin simulates a resignation by scheduling a by-election (section 8.3). |

### 1.2 Agreed after v0.2

The recommended options were agreed.

| # | Decision |
|---|---|
| D12 | Where does the new codebase live? In the voters repository, in new top-level folders: `election-manager/` and `simulator/{engine,api,ui}`. The Go parts share one module, `go/`, so they can share the database and clock code, but build separate images. Keeping them with `db/*.sql` keeps schema changes in one pull request. |
| D13 | Should the simulator also fill in candidates for national elections an admin schedules, or only for by-elections? Both. At the nomination deadline it adds the parties that stood in the constituency last time and aren't already standing. Candidates an admin adds are kept. |
| D14 | How are the simulator UI and API reached? On the same host as the voters UI: `/simulator/` for the UI and `/api/simulator/**` for its API. The browser then shares the voters sign-in token, with no CORS configuration. |
| D15 | Marriages, when work is split across workers. A worker matches partners within its own range of constituencies. Ranges are large (650 constituencies across a handful of workers), so this is barely noticeable. |

## 2. Scope

**In scope**

- Parties, elections, contests, candidates, ballots and votes.
- The 2024 general election, from `data/2024-results-by-constituency.csv`.
- A minimum number of voters in every constituency.
- Sitting MPs, vacancies and automatic by-elections.
- The parliament API and chamber screen.
- Creating elections, nominating candidates, and voting.
- The election manager.
- The virtual clock.
- The simulator: UI, API, manager and workers, with population changes, candidate nominations, simulated voting and election forecasts.
- Deployment and documentation.

**Out of scope** (possible follow-ups)

- Postal and proxy votes, deposits and spending limits.
- Emigration.
- Boundary changes.
- MPs changing party.

## 3. Components

```text
                    voters.<domain>
        ┌───────────────┬───────────────────────────────┐
        │ /  /api/**     │ /simulator/  /api/simulator/** │
        ▼                ▼
   voters-api        sim-api (Java) ──HTTP──► sim-manager (Go, Deployment, 1 replica)
   (existing,             │                       │ scales, assigns ranges
    UI, voting,           │                       ▼
    elections admin,      │                  sim-worker-0..N-1 (Go, StatefulSet)
    parliament)           │                       │
        │                 │    election-manager (Go, StatefulSet, 1 replica, no API)
        └────────┬────────┴───────────┬───────────┘
                 ▼                    ▼
                    PostgreSQL (one schema, db/*.sql)
```

| Component | Language | Kubernetes | Responsibility |
|---|---|---|---|
| `voters-api` | Java (existing) | Deployment | Everything in sections 7 and 11: the member on constituencies, elections admin, candidates, the ballot, the parliament, `/api/clock`, and the voters web UI including the parliament screen. |
| `election-manager` | Go | StatefulSet, 1 replica, plus a Postgres advisory lock | Election status changes, the count and declaration, vacancy detection and calling by-elections (section 8). Its only HTTP endpoint is `/healthz`. |
| `sim-api` | Java (Spring Boot) | Deployment | The simulator's configuration and clock API (section 10.2). It serves the React UI, signs users in through `voters-api`, and talks to `sim-manager`. |
| `sim-ui` | React, JavaScript (Vite) | Bundled into `sim-api` | Section 10.4. |
| `sim-manager` | Go | Deployment, 1 replica, plus the advisory lock | Advances simulated days, splits constituencies into ranges and assigns them to workers, scales the worker StatefulSet, runs the steps that cross ranges, applies the polling-day cap, and computes forecasts. It has an internal HTTP API for `sim-api` (section 10.3). |
| `sim-worker` | Go (same binary, `--mode=worker`) | StatefulSet; `sim-manager` sets the replica count | For its constituencies: life events, nominations and polling-day voting (section 10.5). |

## 4. Data model

New SQL files go in `db/`, each with its entry in `bin/create-tables.sh`'s `TABLE_DEPENDENCIES`. JPA entities are added in `voters-api` for the tables it uses.

### 4.1 Changes to existing tables

| Table | Change |
|---|---|
| `addresses`, `"con-postcodes"` | Add `invented BOOLEAN NOT NULL DEFAULT FALSE`. |
| `users.sql` | `sync_citizen_users` uses `sim_today()` instead of `current_date`. |

### 4.2 Elections

**`parties`**: `code VARCHAR(10) PRIMARY KEY`, `name`, `colour CHAR(7)`, and `abstains BOOLEAN DEFAULT FALSE`. Parties that abstain don't take their seats; SF is seeded `TRUE`. The seeded parties are:

| Code | Party | Code | Party |
|---|---|---|---|
| `CON` | Conservative | `DUP` | Democratic Unionist Party |
| `LAB` | Labour | `SF` | Sinn Féin |
| `LD` | Liberal Democrats | `SDLP` | Social Democratic and Labour Party |
| `RUK` | Reform UK | `UUP` | Ulster Unionist Party |
| `GREEN` | Green | `APNI` | Alliance Party of Northern Ireland |
| `SNP` | Scottish National Party | `TUV` | Traditional Unionist Voice |
| `PC` | Plaid Cymru | `SPK` | Speaker |
| `IND` | Independent | `INVALID` | Invalid |

**`elections`**:

| Column | Notes |
|---|---|
| `id` | |
| `name` | |
| `election_date DATE` | |
| `type` | `NATIONAL` or `BY_ELECTION` |
| `status` | `SCHEDULED`, `OPEN`, `CLOSED` or `DECLARED` |
| `polls_open TIME DEFAULT '07:00'`, `polls_close TIME DEFAULT '22:00'` | |
| `opened_at`, `closed_at`, `declared_at` | |
| `created_by` | `admin`, `election-manager` or `loader` |

**`contests`**: `id`, `election_id`, `constituency_id`, `electorate`, `winner_candidate_id`, and `UNIQUE (election_id, constituency_id)`. A constituency can't be in two elections that are both undeclared.

**`candidates`**:

| Column | Notes |
|---|---|
| `id` | |
| `contest_id` | |
| `party_code` | |
| `citizen_id` | `NULL` only for `INVALID` |
| `votes` | `NULL` until the contest is declared |
| `nominated_by` | `admin`, `simulator` or `loader` |

Each citizen stands at most once per contest. There is one candidate per party per contest, except `IND`, enforced by a partial unique index. Every contest has one `INVALID` candidate, which holds the spoilt ballots.

**`ballot_papers`** and **`votes`** (D2):

- `ballot_papers(contest_id, voter_id, simulated BOOLEAN, PRIMARY KEY (contest_id, voter_id))` records who has voted.
- `votes(id UUID DEFAULT gen_random_uuid(), contest_id, candidate_id)` records what was voted. It has no voter, time or sequence number.
- A ballot paper and its vote are inserted in one transaction. That transaction holds a `FOR SHARE` lock on the election row, and requires the election to be `OPEN` and the virtual time to be within polling hours.

**`vacancies`**:

| Column | Notes |
|---|---|
| `id` | |
| `constituency_id` | |
| `member_citizen_id` | |
| `party_code` | |
| `contest_id` | The contest the member won |
| `vacated_on DATE` | |
| `reason` | `DEATH`, or `RESIGNATION` when an admin schedules a by-election while the member is alive |
| `by_election_id` | |
| `filled_on DATE` | |

**`sitting_members`** view (`db/extras.sql`): for each constituency, the winner of its most recent contest whose election is `DECLARED`, unless that member has an open vacancy (one with no `filled_on`). A seat with an open vacancy is shown as vacant.

### 4.3 Clock and simulator

**`sim_clock`** is a single row, from which the virtual time is calculated:

`sim_now = anchor_sim + (real now − anchor_real) × effective_rate`

| Column | Notes |
|---|---|
| `anchor_real`, `anchor_sim` | |
| `rate` | The requested rate, from 1 (real time) to 1440 (one day a minute); default 24, one day an hour |
| `effective_rate` | Lower than `rate` during the polling-day cap |
| `paused` | |
| `processed_date` | |

`sim_now()` and `sim_today()` are SQL functions. Any change re-anchors at the current virtual time, so the clock never jumps, and it never goes backwards.

The simulator tables are:

| Table | Contents |
|---|---|
| `sim_config(key, value JSONB)` | Population rates, the voting profile, the worker count and the cap (section 10.6) |
| `sim_election_settings(election_id, settings JSONB, locked BOOLEAN)` | Each election's forecast (section 10.7); locked when polling day starts |
| `sim_shards(shard, constituency_ids INT[], epoch)` | Each worker's range |
| `sim_tasks(sim_date, shard, epoch, kind, status, counts JSONB, started_at, finished_at, error)` | Daily work for each worker: `PENDING`, `RUNNING`, `DONE` or `FAILED` |
| `sim_events(sim_date, counts JSONB)` | Daily totals |
| `sim_excluded_citizens(citizen_id, reason)` | Citizens the simulator never acts for. `load-test-people.py` adds the test people, and admins can add others. |

## 5. Virtual clock

| Consumer | How it gets the date |
|---|---|
| SQL | `sim_today()`, `sim_now()` |
| Python loaders | `db/simclock.py`'s `sim_today(conn)`, which falls back to the real date before `sim_clock` exists |
| `voters-api` | A `SimClock` bean (a `java.time.Clock`, cached for 5 seconds), and `GET /api/clock` for every signed-in user |
| Go | A `clock` package that reads `sim_now()` |
| `sim-api` | Reads and writes `sim_clock`, the only component that changes it apart from the manager's cap |

Token expiry and signing keys stay on real time.

## 6. Loaders

The new order in `bin/load-data.sh`: … → voters → **top-up-constituencies** → **election-results** → test-people → users.

### 6.1 `db/top-up-constituencies.py`

This makes sure every constituency has at least 100 registered voters, or 1000 if there are 1,000,000 or more citizens.

1. It counts voters per constituency through their address.
2. It reuses the constituency's existing addresses, up to 3 voters each.
3. It invents addresses: a house number and a street from `db/street-names.txt`, at the constituency's postcodes, in the most common place nearby.
4. It invents `BT` postcodes for the Northern Ireland constituencies, which have none.
5. It creates adults with birth records and some marriages, using `load-synthetic-people.py`'s logic, moved into `db/synthetic.py`.
6. It registers them at those addresses.

It is seeded, and only fills shortfalls, so running it again adds nothing.

### 6.2 `db/load-election-results.py`

Arguments: `--results-csv`, `--constituencies-csv` (`parl_constituencies_2025.csv`), `--election-date 2024-07-04`, `--name "General election 2024"`, `[--replace]`, `[--random-seed]`.

1. **Matching constituencies.** It builds a map from GSS code to `short_code` out of `parl_constituencies_2025.csv` (`gss_code` → `short_code`), and matches each results row's `ONS ID` through it to `constituencies.code`. All 650 match; an unmatched row is an error. GSS codes aren't stored.
2. **Election and contests.** It upserts the parties, then creates the election (`NATIONAL`, `DECLARED`, `created_by = loader`) and its contests, with `electorate` from the CSV.
3. **Winner.** It creates a new citizen for the winner, using the member's name and gender, with status `B` and a birth record making them 30 to 65 on the election date. They are registered at an address in the constituency they represent. Their party is `First party` (`Ind` → `IND`, `Spk` → `SPK`).
4. **Losing candidates.** One for each party column with votes. Each is an existing voter in the constituency who was eligible on the election date, is still alive, and has status `B` or `N`.
5. **Other candidates (D3).** The remainder of `All other candidates` is split into `IND` candidates, none with more votes than the runner-up (the winner's votes minus `Majority`).
6. **Spoilt ballots.** An `INVALID` candidate with `Invalid votes`.
7. **Checks.** Each contest's votes must sum to `Valid votes`, and the winner's lead must equal `Majority`.

**Expected seats:** LAB 411, CON 121, LD 72, SNP 9, SF 7, IND 6, RUK 5, DUP 5, GREEN 4, PC 4, SDLP 2, SPK 1, APNI 1, TUV 1, UUP 1.

### 6.3 `db/load-test-people.py`

This also inserts the test people into `sim_excluded_citizens`.

## 7. Voters API changes

### 7.1 Constituencies

`ConstituencyDto` gains `member`: `{citizenId, voterId, name, partyCode, partyName, partyColour, contestId, electedOn}`, or a `vacancy`: `{vacatedOn, reason, byElectionId, byElectionDate}`. Both come from `sitting_members` and `vacancies`, fetched for a whole page at a time. Lists can be filtered with `partyCode=` and `vacant=true`.

### 7.2 New endpoints

| Endpoint | Notes |
|---|---|
| `/api/parties` | Read by everyone. Changes need the `elections` scope nationally. |
| `GET /api/elections`, `POST /api/elections` | `POST` takes `{name, electionDate, type, constituencyId?}`. It creates a `SCHEDULED` election and its contests, each with an `INVALID` candidate. A by-election for a seat whose member is still sitting records a `RESIGNATION` vacancy dated today, so the seat shows as vacant from then. |
| `PUT /api/elections/{id}`, `DELETE /api/elections/{id}` | Allowed only while the election is `SCHEDULED`. Status is changed only by the election manager. |
| `GET /api/contests`, `GET /api/contests/{id}` | Candidates; once declared, votes, share, turnout and majority, plus the change since the previous contest in that constituency. |
| `/api/candidates` | Nominations are allowed while the election is `SCHEDULED`, and only for eligible citizens (D4). They are made by national `elections` admins, or that constituency's admins. |
| `GET /api/vacancies` | |
| `GET /api/parliament?date=&compareTo=` | Section 11.2. |
| `GET /api/ballot`, `POST /api/ballot` | Voting (section 7.3). |
| `GET /api/clock` | |

### 7.3 Voting

A user can vote if they are a citizen who is alive, at least 18 on polling day, has status `B` or `N`, and is registered (`registration_date` ≤ the election date) at an address in the contest's constituency. The election must be `OPEN` and the virtual time within `polls_open` and `polls_close`.

`POST /api/ballot` takes `{contestId, candidateId}`. To spoil the ballot, the candidate is the contest's `INVALID` candidate. The response is `201`, `403` if the user isn't eligible, or `409` if they've already voted or the poll isn't open. `GET /api/ballot` returns the open contest, its candidates and whether the user has voted, never their choice.

### 7.4 Access control

| Scope | Change |
|---|---|
| `reference` | Adds `parties`, `elections`, `contests`, `candidates`, `vacancies` and `parliament`, read (D5). |
| `elections` (new, per constituency) | `elections` and `parties`, national only; `candidates`, in the contest's constituency. |
| `simulator` (new, national only) | `simulator`, `READ` and `UPDATE`. `sim-api` checks it through `voters-api`'s `GET /api/auth/me` permissions. |

**Candidates' voter records (D11).** `ResourcePolicy.candidatesIn(constituencies)` matches voters whose citizen has been a candidate in those constituencies. `AccessControl` adds it to `voters` `READ` wherever the user can read `constituencies`, which through `reference` is every signed-in user. The whole voter record, including the address, is returned.

## 8. Election manager (Go)

This is a backend processor with no API apart from `/healthz` and metrics. It runs as one StatefulSet replica and takes a Postgres advisory lock, so a second pod during a rollout stays idle. It ticks every 2 real seconds, reading `sim_now()`.

### 8.1 Status changes

| Change | When | Actions |
|---|---|---|
| `SCHEDULED` → `OPEN` | `sim_today` ≥ election date | Count each contest's `electorate`: registered, eligible electors. A contest with no candidates apart from `INVALID` is logged as a warning. |
| `OPEN` → `CLOSED` | `sim_today` > election date | Taken with `SELECT … FOR UPDATE` on the election row, so any ballot still being written finishes first and none come after. |
| `CLOSED` → `DECLARED` | Next tick | Count `votes` per candidate into `candidates.votes`. The winner is the non-`INVALID` candidate with the most votes; a tie is decided by lot (seeded random) and logged. Set `winner_candidate_id` and `declared_at`, and mark the constituencies' vacancies `filled_on`. |

Each change is idempotent, so a restart resumes where it stopped.

### 8.2 Vacancies

Every simulated day, the election manager looks for sitting members (the winners of their constituency's latest declared contest) who have died with no open vacancy. It covers deaths caused by the simulator and deaths recorded by an admin in the voters UI. For each, it inserts a `DEATH` vacancy dated the day of death.

### 8.3 By-elections

For each open vacancy with no `by_election_id`, the election manager creates a `BY_ELECTION`:

- dated the **fourth Thursday after the vacancy**, counting Thursdays strictly after `vacated_on`;
- with `created_by = election-manager`;
- named "`<Constituency> by-election <year>`";
- with its contest and `INVALID` candidate.

It then links the vacancy to it. For a resignation, the admin schedules the by-election through the API (7.2), which records the vacancy itself.

## 9. Nominations by the simulator

At the nomination deadline (`nominations.daysBefore`, default 19 days before polling day), the worker that owns each `SCHEDULED` contest adds candidates (D13):

1. **The previous candidates**, from the constituency's latest declared contest, for each party apart from `INVALID`. Each is kept if they are still alive, still eligible, still registered at an address in the constituency, and not standing elsewhere in this election.
2. **Replacements**, for the outgoing member (the incumbent whose death or resignation caused a by-election) and for any previous candidate who no longer qualifies. A replacement is a new candidate for the same party: an eligible voter in the constituency chosen at random, who isn't excluded (`sim_excluded_citizens`).
3. **Admins' nominations are kept.** Parties that already have a candidate are skipped.
4. **`IND` candidates** are carried forward the same way, keeping their number.

These candidates have `nominated_by = simulator`.

## 10. Simulator

### 10.1 Layout (D12)

```text
voters/
  go/                      one Go module, two binaries
    cmd/election-manager/
    cmd/sim-engine/        --mode=manager | --mode=worker
    internal/{db,clock,lock,elections,vacancies,shard,population,nominations,voting,forecast,k8s,health}
  simulator/api/           Java 21, Spring Boot, a Maven module in the root pom
  simulator/ui/            React and Vite, JavaScript, built into simulator/api's static resources
  deploy/election-manager/ StatefulSet, ServiceAccount
  deploy/sim/              sim-api Deployment and Service, sim-manager Deployment and Service, sim-worker
                           StatefulSet, RBAC, Ingress paths
```

### 10.2 `sim-api` (Java)

`sim-api` signs users in by passing the bearer token to `voters-api`'s `GET /api/auth/me`, and caches the result for 30 seconds. It requires `simulator` `READ`, or `UPDATE` for changes. The sign-in page posts to `voters-api`'s `/api/auth/login` on the same host (D14).

| Endpoint | Notes |
|---|---|
| `GET /api/simulator/clock` | `{simNow, rate, effectiveRate, paused, processedDate, lagDays, cappedBy}` |
| `PUT /api/simulator/clock/rate` | Takes `{rate}` or `{preset}`. The rate must be between 1 and 1440. |
| `POST /api/simulator/clock/advance` | Takes `{to}` or `{days}`. Going backwards is `400`. |
| `PUT /api/simulator/clock/paused` | |
| `GET /api/simulator/workers`, `PUT /api/simulator/workers` | `GET` returns the manager's status: shards, constituencies and population per shard, current task and lag. `PUT` takes `{count}`, 1 to 32, which fixes the count, or 0 for the manager to choose it (step 4 in section 10.3). |
| `POST /api/simulator/workers/retry` | Gives the failed daily tasks of the days not yet processed their attempts again and runs them now, clearing a processing stop (step 2 in section 10.3). Returns `{retried, status}`. |
| `GET /api/simulator/config`, `PUT /api/simulator/config` | Population rates, voting profile, nominations and cap (10.6). Values are checked against their ranges. |
| `GET /api/simulator/elections` | Upcoming and open elections, with their forecast settings. |
| `GET /api/simulator/elections/{id}/forecast`, `PUT /api/simulator/elections/{id}/forecast` | Section 10.7. `PUT` returns `409` once polling day has started. |
| `POST /api/simulator/elections/{id}/projection` | Takes forecast settings and returns projected seats without saving, from `sim-manager`. |
| `GET /api/simulator/events?from=&to=` | Daily totals. |
| `GET /api/simulator/exclusions`, `POST /api/simulator/exclusions`, `DELETE /api/simulator/exclusions` | Citizens the simulator never acts for. |

`sim-api` writes the configuration to the database, then calls `sim-manager`'s `POST /internal/reload`.

### 10.3 `sim-manager` (Go)

This runs as one replica with the advisory lock, following the prober's manager. It ticks every second. On each tick it:

1. **Assigns ranges.** If the worker count or the population has changed, it splits the constituencies, ordered by id, into `count` contiguous ranges with roughly equal numbers of voters. It writes them to `sim_shards` with a new `epoch`, and scales the `sim-worker` StatefulSet through the Kubernetes scale subresource (RBAC as in the prober). Ranges only change between simulated days.
2. **Runs daily processing.** For each day D after `processed_date` up to `sim_today`:
   - it creates a `DAILY` task for each shard, with that shard's share of the national immigration count;
   - it waits until every task is `DONE`; a `FAILED` task is retried after a backoff, 10 seconds, a minute, then 5 minutes, from its `finished_at`. One that failed with a transient error, e.g. connection refused, a timeout or a 5xx response, is retried every 5 minutes for as long as it lasts; one that failed 3 times with another error stops processing, with the error shown in the UI, logged once and in the `sim_manager_processing_stopped` gauge. The manager runs it again by itself every 30 minutes, so processing resumes once the cause is fixed, and `POST /api/simulator/workers/retry` runs it again now;
   - it runs the steps that cross ranges: `sync_citizen_users` and the `sim_events` totals;
   - it advances `processed_date`.
3. **Applies the polling-day cap (D6).** From 18:00 the evening before polling day until the election is `CLOSED`, it sets `effective_rate = min(rate, pollingDayMaxRate)`, re-anchoring the clock. Afterwards it restores `rate`. If the day before polling day isn't processed yet, e.g. after advancing the clock on a slow database, it holds `effective_rate` at 1, real time, until it is: votes are cast only once that day is processed, so otherwise the polls could close before anyone voted.
4. **Chooses the worker count.** Unless `workers.count` is set, it chooses the count, from `--min-workers` to `--max-workers` (`SIM_MIN_WORKERS` and `SIM_MAX_WORKERS`, 1 and 4 by default, 1 and 12 on EKS from the app's `simMaxWorkers` config), so each simulated day is processed in a small share of the real time it lasts, `86400 / effective_rate` seconds. After each day it updates that count's smoothed day time. It adds a worker when a day takes more than half the day's real time, or another day is already due, and doubles the count while two or more are; it removes one when a day takes less than 15%. It waits three days between changes, and it stops adding workers when the last ones didn't make the days at least 10% faster, as then the database, not the workers, is the limit. The status shows the count, the bounds, the reason for the last change and the day time.

Its internal API (ClusterIP only, called by `sim-api`) has `GET /internal/status`, `POST /internal/reload`, `POST /internal/retry` and `POST /internal/projection`. The projection uses the same forecast code as the workers, so there is one implementation of the model.

### 10.4 Simulator UI (React)

| Page | Contents |
|---|---|
| Clock | The virtual date and time, the rate (presets: real time, one day an hour, one day a minute, plus a slider), advance to a date, pause and resume, and the lag. |
| Workers | The worker count, and each shard's constituency range, population, last task and its duration. |
| Population | Rates (10.6) with their defaults, and daily event totals as a chart. |
| Elections | Upcoming elections. Each opens a forecast editor (10.7): turnout, national vote shares, nation overrides and model, with the projected seats table and chamber updating as the values change. |
| Voting profile | Polling-day hourly weights as an editable bar chart. |
| Exclusions | Citizens never acted for. |

The chamber drawing is a framework-free module, `chamber.js` (11.3), used by both the voters UI and this one.

### 10.5 `sim-worker` (Go)

Each worker finds its range from `sim_shards`, using the ordinal in its pod name.

- **Daily tasks.** It claims its shard's `PENDING` task with `SELECT … FOR UPDATE SKIP LOCKED`, at the current epoch. It then runs, for its constituencies: births, deaths, registration at 18, marriages and divorces (D15), moves (including out of the range), immigrants, and nominations (section 9). It records the counts.
- **Polling day.** While an election is `OPEN` and the virtual time is within polling hours, every tick it brings each of its contests up to

  `target(t) = turnout × eligible electors × profile_cdf(t)`

  simulated ballots. It casts the difference, in batches, for random eligible voters who haven't voted and aren't excluded. Each voter's choice is drawn from the contest's forecast shares (10.7). Ballots that people cast themselves count as part of turnout.
- **Population events through the voters API.** With `population.mode` `api`, the default when the worker has the API's address and the simulator user's password (`VOTERS_SIMULATOR_PASSWORD`, the `voters-db` secret's `PGPASSWORD` in the cluster), the day's events are recorded through `voters-api` as its `simulator` user, which the API adds at start with `READ`, `CREATE` and `UPDATE` nationally in the `voters`, `registrars` and `citizens` scopes: deaths with `PUT /api/citizens/{id}/deceased`; births and immigrants with `POST /api/citizens` and `POST /api/births`; registrations and immigrants' with `POST /api/voters`; marriages with `POST /api/marriages`, the wife's surname with `GET` and `PUT /api/citizens/{id}` and `POST /api/citizen-changes`, and her move with `GET /api/voters/citizen/{id}` and `PUT /api/voters/{id}`; divorces with `GET` and `PUT /api/marriages/{id}`; and moves with `GET` and `PUT /api/voters/{id}` for each voter in the household. A `PUT` sets all of a record's fields, so each change is a `GET` of the record, changed, then a `PUT`. The session signs in once and again if its token is refused. The task's transaction then only reads and keeps its `sim_residents` table up to date, as the API commits each change itself; so that a retried task doesn't repeat them, each event's progress is saved in the task's `sim_tasks.counts` outside the transaction, and a retry records only what's left. The API's 4xx refusals are skipped and logged, other failures fail the task, to be retried. The worker's metrics count each call's requests, seconds and errors, `api_population_<call>_…`. With `population.mode` `direct` the events are written in the task's transaction.
- **Voting through the voters API.** With `voting.mode` `api`, the default when the worker has the API's address (`VOTERS_API_URL`, `http://voters-api:8080` in the cluster), each chosen voter acts as a citizen does, so polling day is a load test of `voters-api`: it signs in with `POST /api/auth/login` as its citizen's user (username the citizen id, password `password-<id>`, see `sync_citizen_users`), gets its ballot with `GET /api/ballot`, checks it's for the contest, votes with `POST /api/ballot` and signs out. Only voters with such a user are chosen. A worker casts up to `voting.apiBatch` votes a tick, shared between its contests by their shortfall, `voting.apiConcurrency` at a time; those not cast are cast in later ticks, as the targets count the ballots cast. The API's refusals, 401 at sign in and 403 or 409 when voting, are counted as skipped, other errors as failed. The worker's metrics count the votes cast, skipped and failed, and each call's requests, seconds and errors. If the API can't keep up, the votes fall behind the profile and turnout is lower than forecast: `pollingDayMaxRate` slows the clock. With `voting.mode` `direct` the ballots are inserted in the database, in batches.

### 10.6 Configuration (`sim_config`)

| Key | Default | |
|---|---|---|
| `workers.count` | unset, the manager chooses the count | 1 to 32, fixes the count |
| `births.perThousand` | 10 | per year |
| `deaths.model` | The loader's age curve | |
| `registration.at18Probability`, `registration.delayDays` | 0.9, 0–30 | |
| `marriages.perThousandAdults` | 4 | |
| `divorces.perThousandMarriages` | 8 | |
| `moves.perThousandHouseholds`, `moves.otherConstituencyShare` | 90, 0.3 | |
| `immigration.perThousand` | 5 | |
| `nominations.daysBefore`, `nominations.autoFill` | 19, `NATIONAL_AND_BY_ELECTION` | D13 |
| `pollingDayMaxRate` | 24 | D6 |
| `voting.hourlyWeights` | 07:00 8, 08:00 9, 09:00 6, 10:00 to 15:00 5 each, 16:00 6, 17:00 8, 18:00 9, 19:00 9, 20:00 8, 21:00 7 | A peak before work and in the evening. The weights are normalised. |
| `voting.defaultTurnout`, `voting.spoiltShare`, `voting.localNoise` | 0.60, 0.003, 0.02 | Used when an election has no forecast settings |
| `population.mode` | `api` if the worker has the API's address and `VOTERS_SIMULATOR_PASSWORD` | How the day's events are recorded, see 10.5 |
| `voting.mode`, `voting.apiBatch`, `voting.apiConcurrency` | `api` if the worker has the API's address, 500, 8 | How polling day's votes are cast, see 10.5 |

### 10.7 Election forecasts (D7)

Each election has settings like Electoral Calculus's user-defined poll. They can be edited until polling day starts:

```json
{
  "turnout": 0.62,
  "turnoutByConstituency": {"123": 0.55},
  "model": "PROPORTIONAL",
  "shares": {"GB": {"CON": 0.22, "LAB": 0.30, "LD": 0.13, "RUK": 0.20, "GREEN": 0.09, "OTHER": 0.06},
             "Scotland": {"SNP": 0.33},
             "Wales": {"PC": 0.14},
             "Northern Ireland": null},
  "localNoise": 0.02
}
```

How each constituency's shares are calculated:

1. **Baseline.** The constituency's latest declared result, by party. Each party's national baseline is its share of the vote in the latest `NATIONAL` election.
2. **Change.** For each party with a target share:
   - `UNIFORM`: add the change in national share (target − baseline) in every constituency.
   - `PROPORTIONAL`, the default: multiply by target ÷ baseline, similar to Electoral Calculus's strong transition model.
   - Nation overrides apply within that nation. Northern Ireland keeps its baseline unless given shares.
3. **Clamp and normalise.** Negative shares are clamped to zero, a random local swing of ±`localNoise` is added, and the shares are scaled to sum to 1.
4. **Parties standing.** A party that isn't standing in the contest is dropped and the rest scaled up. A party standing with no baseline gets the `OTHER` share split among the new candidates.
5. **Spoilt ballots.** Taken out first, at the constituency's last spoilt share.

The projection endpoint returns the projected seats by party, the change from the current parliament, and each constituency's projected winner and margin. The forecast editor shows them, with the chamber drawing.

If an election has no settings, the baseline is used unchanged with `voting.defaultTurnout`.

## 11. Parliament

### 11.1 Rules

- **Seats** are the `sitting_members` on a date: 650, less any vacancies.
- **Government** is the party with an outright majority. If there isn't one, it is the largest party, and the parliament is labelled hung.
- **Speaker:** the `SPK` member sits in the chair and isn't counted for any party.
- **Abstaining parties** (`parties.abstains`, i.e. SF) are shown in their own block.
- **Working majority** = government seats − (all seats − Speaker − abstainers − vacancies − government seats).
- **Majority needed:** 326 of 650.

### 11.2 `GET /api/parliament?date=&compareTo=`

`date` defaults to `sim_today`. `compareTo` is an election id, defaulting to the previous `NATIONAL` election. The response:

```json
{"asOf": "2027-03-01", "seats": 650, "majorityNeeded": 326, "government": "LAB", "hung": false,
 "workingMajority": 174, "vacant": 1,
 "parties": [{"code": "LAB", "name": "Labour", "colour": "#E4003B", "seats": 410, "change": -1, "abstains": false}, …],
 "members": [{"constituencyId": 12, "constituency": "Aldershot", "citizenId": 812345, "voterId": 700112,
              "name": "…", "partyCode": "LAB", "electedOn": "2024-07-04", "byElection": false}, …],
 "vacancies": [{"constituencyId": 40, "constituency": "…", "partyCode": "CON", "vacatedOn": "2027-02-11",
                "reason": "DEATH", "byElectionDate": "2027-03-11"}]}
```

`GET /api/parliament/history?from=&to=` returns seats by party at each declaration and vacancy in the range, for the change-over-time chart.

### 11.3 Parliament screen (voters UI, `#/parliament`)

A link in the main navigation, visible to every signed-in user.

```text
┌──────────────────────────────────────────────────────────────────────────────────┐
│ Parliament                           As of [2027-03-01 ▾]   Compare with [GE 2024 ▾] │
│ Labour government · working majority 174 · 1 vacant seat                         │
├──────────────────────────────────────────────────────┬───────────────────────────┤
│  Opposition benches                                   │ Party        Seats  Change │
│  ●●●●●●●●●●●●●○○○○○○○○○○○○●●●●●●●  ●●● ●● ●          │ ■ Labour      410    −1    │
│  ●●●●●●●●●●●●●○○○○○○○○○○○○●●●●●●●  ●●● ●●            │ ■ Conservative 121          │
│ [Spk]  ─────────────── the floor ───────────────  │ ■ Lib Dem      72          │
│  ●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●  │ …                          │
│  ●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●●  │ ◌ Vacant        1          │
│  Government benches            ▲ 326                   │ Sinn Féin 7: don't sit     │
│                                                       │ Speaker: not counted       │
│  Doesn't take seats ●●●●●●●     Vacant ◌                │                           │
├──────────────────────────────────────────────────────┴───────────────────────────┤
│ Seats over time (stacked by party, declarations and vacancies marked)            │
│ Members: [party filter ▾] [search]  Constituency · Member · Party · Elected        │
└──────────────────────────────────────────────────────────────────────────────────┘
```

- **Chamber (SVG).** Drawn in the Westminster style rather than as a semicircle:
  - The Speaker's chair is at the left end.
  - The government benches run along the bottom, the opposition benches along the top facing them, with the floor between.
  - Each side is a grid of dots, 5 rows deep by default, filled column by column from the Speaker's end.
  - The government party sits nearest the Speaker on its side. The opposition parties follow in order of size, largest nearest the Speaker, with a gap between parties.
  - Abstaining parties and vacant seats sit in separate blocks below. Vacant seats are hollow grey dots, styled the colour of the party that last held them.
  - A marker on the government benches shows the 326th seat.
  - The `viewBox` scales with the window. Below 900 px the legend moves under the chamber.
- **Legend table.** Party, colour swatch, seats and change since the comparison election, sorted by seats, with rows for Speaker, vacant and abstaining. It is the text alternative to the chamber, and its rows are buttons.
- **Interaction.**
  - Hovering over or focusing a dot shows a tooltip with the member, constituency, party and date elected.
  - Clicking a dot opens a side panel with the member's name, linking to their voter record, and the constituency's contests.
  - Clicking a legend row highlights that party's dots, dims the others and filters the members table.
  - The dots can be reached with the keyboard: arrow keys move between them, and Enter opens the panel.
- **As of and Compare.** Picking a date redraws the parliament on that date. Compare picks a past election for the change column. Both are kept in the URL, e.g. `#/parliament?date=2027-03-01&compareTo=1`.
- **Seats over time.** A stacked chart from `/api/parliament/history`, with markers for elections and vacancies. Clicking a point sets the date.
- **Members table.** The `members` and `vacancies` in the response, with filters and sorting, as in the other lists.
- **Accessibility.** The SVG has `role="img"` and an `aria-label` summarising the result (for example "Labour 410, Conservative 121, … 1 vacant"). Parties are told apart by legend labels as well as colour. Party colours are checked for contrast against the background, and dots get an outline where needed.
- **Refreshing.** While an election is being declared, the screen re-reads `/api/parliament` every 30 seconds, and changed seats animate between parties.

`chamber.js` exports `renderChamber(svg, parliament, options)`, which the simulator UI also uses for projected seats (10.4).

### 11.4 Elsewhere in the voters UI

- **Header:** the virtual date and rate.
- **Constituencies:** a member column (in party colour, linking to the member's voter record) or "Vacant, by-election `<date>`".
- **Elections and contests:** pages for both, with the forms to create elections and add candidates, results with share bars, turnout, majority and change.
- **Ballot** (`#/ballot`): shown when the user has an open contest. Candidates as radio buttons plus "Spoil my ballot", with a confirmation step and a note of when they voted.

## 12. Deployment

- **Images:** `voters-api` (existing), `voters-election-manager`, `voters-sim-engine` (manager and worker), `voters-sim-api`, `voters-mcp`, the read-only MCP server, issue #69, and `voters-chat`, the chat service, issue #71. All are multi-platform, for kind on Apple silicon and EKS, built by `bin/build-images.sh`.
- **Kustomize:** `deploy/election-manager` and `deploy/sim` are included by `deploy/kind` and `deploy/eks`, which patch the database host. The worker StatefulSet leaves out `replicas`, as the manager sets it.
- **Ingress:** the existing Ingress gains `/simulator` and `/api/simulator` paths to `sim-api` (D14).
- **Cluster repository:** `aws-eks-voters` gets the new image tags for kind and EKS, committed straight to `main`.

## 13. Testing and acceptance

| Area | How |
|---|---|
| Clock | Unit tests in Java and Go for the anchor calculation, rate changes, the cap, pausing and refusing to go backwards. |
| Election manager | Go unit tests for the status changes, counting, ties, vacancy detection and the fourth-Thursday date (including deaths on a Thursday and across a month or year end). Integration tests against Postgres (Testcontainers or a kind database) for the whole lifecycle. |
| Ballot | Tests for eligibility, double voting, spoiling, voting outside polling hours, and that `votes` holds no voter. |
| Access | `AccessControlTest` for candidates' voter records, the new scopes and constituency nominations. |
| Loaders | `bin/check-elections.sh`: 650 contests, the seat totals, sums, majorities and the voter target. |
| Simulator | Go tests for range assignment (stable, balanced by population), task claiming, each life-event rule, nominations and the forecast model, with golden projections for a fixed set of shares. On kind: change the worker count while running; kill a sitting MP and check the vacancy, the by-election on the fourth Thursday, the nominations, voting through the day with the expected peaks, and the declaration. |
| Parliament screen | In Chrome: the 2024 totals, the government side, the Speaker and SF blocks, a vacancy appearing, the date and compare controls, keyboard navigation and the narrow layout. |

## 14. Risks and limitations

- **Capacity.** Polling-day voting at one day an hour with 1,000,000 or more voters means about 600,000 ballots in 37.5 real minutes, around 270 a second across the workers. The batched inserts need measuring, and the cap gives headroom.
- **Partners from other ranges.** Marriages within a worker's range (D15) never match partners across ranges.
- **The forecast** is a simple swing model, not a prediction.
- **Access query cost.** The access subqueries for voters (domicile and candidates) need measuring at 100,000 or more citizens.

---

## 15. Implementation notes (release 0.1.0)

Built as planned, with these details settled during implementation and testing:

- **Layout.** The Go code is in `go/`, with `cmd/election-manager` and `cmd/sim-engine`, and the simulator's UI and API in `simulator/ui` and `simulator/api` (D12).
- **Polls.** Voting, simulated or not, is allowed from `polls_open` until `polls_close`; the election manager closes the election at `polls_close` and declares it after counting.
- **No valid votes.** A contest with no candidates, or no valid votes, elects no one. Its seat stays vacant and the election manager calls another by-election, dated as in 8.3 from the day it notices.
- **Clock jumps.** The election manager follows the clock, but the simulator processes days behind it after the clock is advanced. Nominations therefore also run while the election is `OPEN`, and simulated voting waits until every day before polling day has been processed. Advancing the clock over a polling day skips its simulated voting, and the contest elects no one.
- **Forecast baselines.** A constituency's baseline, and the candidates nominations carry forward, come from its latest declared contest that elected someone.
- **New parties.** A standing party with no baseline that has its own target share in the forecast stands at that share; the others split `OTHER`, as in 10.7.
- **Locking.** `sim-manager` locks a forecast when polling day starts, and the workers load it once, logging the projected winners.
- **Speed.** The manager processes up to five days a tick and waits up to two seconds for the workers, so catching up runs at about a day a second on the kind cluster's data.
- **Population.** The death rates assume a realistic age structure; the loaders' people have ages spread evenly from 18 to 90, so about 3% die in a simulated year. `deaths.gompertzA` can be lowered.

## Document Provenance

### AI Generation Disclosure

| Field | Value |
|---|---|
| AI Involvement | Co-authored |
| AI Model | Claude Opus 5.5 (claude-opus-5-5) |
| AI Platform | Claude Code, VS Code extension (Anthropic) |
| Human Accountable | Paul Carlton |
| Date of Generation | 10 December 2026 |
| Document Status | DRAFT - UNDER REVIEW BY HUMANS |
| Human Oversight Record | Decisions D1 to D15 reviewed and agreed by Paul Carlton on 10 December 2026. The rest is unreviewed. |
| Personal Data Flag | No personal data in this document. The system stores MPs' names from published 2024 results, with invented personal details, on a single private machine (D10). |
| Intended Audience | The voters project owner, for approval, and developers implementing it. |
| Known Limitations | Rates, profile weights and colours are approximate. Capacity at 1,000,000 or more citizens is unmeasured. |
| Confidentiality Classification | INTERNAL |
| Version | v0.3 |

### Input Document Register

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | docs/spec/design.md (uncommitted changes) | Specification | Paul Carlton | Undated | Internal | The requirements. |
| IDR-002 | Review of v0.1 in this conversation | Conversation | Paul Carlton | 10 December 2026 | Internal | Decisions D1 to D11, the architecture, vacancies and by-elections, removing the GSS column, the parliament screen. |
| IDR-003 | 2024-results-by-constituency.csv, parl_constituencies_2025.csv, postcodes_with_con.csv, addresses/*.csv | Dataset | House of Commons Library, mySociety, project data folder | Undated | Public / Internal | Results loading, GSS matching, coverage gaps. |
| IDR-004 | observability/synthetic/prober (README, manager, shard, k8s, chart) | Code File | pc-dae/observability | Undated | Internal | The manager and worker StatefulSet pattern for the simulator. |
| IDR-005 | Electoral Calculus user-defined poll, <https://www.electoralcalculus.co.uk/userpoll.html> | Web Page | Electoral Calculus | Undated | Public | Named by the user as the model for forecast settings. The page itself wasn't read; the design draws on general knowledge of the site. |
| IDR-006 | docs/spec/access-control.md, CLAUDE.md, voters repository sources | Specification / Code File | voters repository | 10 December 2026 | Internal | The existing access control, schema, loaders and services. |
| IDR-007 | AI Training Data / General Knowledge | Internal Knowledge | No specific source document | Undated | Public | UK franchise and by-election practice, Westminster chamber layout, swing models, demographic rates. |
