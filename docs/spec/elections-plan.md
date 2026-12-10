CONFIDENTIALITY: INTERNAL  
STATUS: DRAFT - UNDER REVIEW BY HUMANS

# Parliamentary elections and the simulator: implementation plan

This plan delivers [elections.md](elections.md) in twelve phases. Each phase is one pull request, except phase 12, and leaves the system working. Section numbers in brackets refer to the spec.

Sizes are relative: **S** is up to a day, **M** is two to three days, and **L** is about a week.

```text
1 Clock ─► 2 Schema & loaders ─► 3 Voters API: read ─► 4 Voters API: admin & voting ─► 5 Election manager
                                       │                                               │
                                       ├─► 6 Parliament screen ─► 7 Voters UI: elections & ballot
                                       │
                                       └─► 8 Sim engine core ─► 9 Sim API ─► 10 Simulator UI
                                                    ├─► 11a Nominations & voting (needs 5)
                                                    └─► 11b Population
                                                                         ─► 12 Release
```

Phase 6 (parliament screen) needs only phase 3. Phases 5 and 8 can run in parallel.

## Phase 1: Virtual clock (S)

| Task | Files |
|---|---|
| Add `sim_clock` with `rate` and `effective_rate`, and the `sim_now()` and `sim_today()` functions | `db/sim-clock.sql`, `bin/create-tables.sh` |
| Use `sim_today()` in `sync_citizen_users` | `db/users.sql` |
| Add the Python helper, and use it in the loaders | `db/simclock.py`, `load-synthetic-people.py`, `load-voters.py`, `load-test-people.py` |
| Add the `SimClock` bean and `GET /api/clock`, and replace `LocalDate.now()` | `voters-api` `config/SimClock.java`, `controller/ClockController.java`, `VoterService`, `TokenAuthenticationConverter` |
| Show the virtual date in the voters UI header | `static/js/app.js` |

**Verification:** unit tests for the anchor calculation. A seeded load gives the same results as before.

## Phase 2: Schema, top-up and 2024 results (L)

| Task | Files |
|---|---|
| Add the `invented` columns | `db/addresses.sql`, `db/con-postcodes.sql` |
| Add the parties, elections, contests, candidates, votes and vacancies tables, and the simulator tables (4.3) | `db/parties.sql`, `elections.sql`, `contests.sql`, `candidates.sql`, `votes.sql`, `vacancies.sql`, `sim.sql`, `bin/create-tables.sh` |
| Add the `sitting_members` view and indexes | `db/extras.sql` |
| Move the shared person-generation code into a module | `db/synthetic.py`, `db/load-synthetic-people.py` |
| Add the top-up loader (6.1) | `db/top-up-constituencies.py`, `db/street-names.txt`, `bin/run-top-up-constituencies.sh` |
| Add the results loader, matching GSS codes through `parl_constituencies_2025.csv` (6.2) | `db/load-election-results.py`, `bin/run-load-election-results.sh` |
| Add the test people to `sim_excluded_citizens` (6.3) | `db/load-test-people.py` |
| Add the new steps to the pipeline | `bin/load-data.sh`, `bin/kind-load-data.sh`, `db/loader.Dockerfile`, `deploy/kind/voters-loader.yaml` |
| Add the checks script | `bin/check-elections.sh` |

**Verification:** a full load on kind, followed by `check-elections.sh`. It should show 650 contests, the expected seats, every sum and majority correct, the voter target met, and invented `BT` postcodes. Running both new loaders again adds nothing.

## Phase 3: Voters API, read endpoints (M)

| Task | Files |
|---|---|
| Add entities and repositories for `Party`, `Election`, `Contest`, `Candidate`, `Vacancy` and `SittingMember` | `voters-api` `entity/`, `repository/` |
| Add read services and controllers: parties, elections, contests, candidates, vacancies | `service/`, `controller/` |
| Add `member` and `vacancy` to constituencies, with `partyCode` and `vacant` filters (7.1) | `dto/ConstituencyDto`, `service/ConstituencyService` |
| Add `GET /api/parliament` and `/api/parliament/history` (11.2) | `service/ParliamentService`, `controller/ParliamentController` |
| Add the new resources to `reference`, and the new `elections` and `simulator` scopes | `db/scopes.sql` |
| Make candidates' voter records visible (D11) | `security/ResourcePolicy`, `security/AccessControl`, `service/VoterService` |
| CLI: `parties`, `elections`, `contests`, `candidates`, `vacancies`, `parliament` | `voters-cli/voters-cli.py` |

**Verification:** `AccessControlTest` tests. `/api/parliament` returns the expected 2024 seats. A plain citizen can read an MP's voter record.

## Phase 4: Voters API, election admin and voting (M)

| Task | Files |
|---|---|
| Create, update and delete elections, with contests, `INVALID` candidates and resignation vacancies | `service/ElectionService` |
| Candidate nomination rules | `service/CandidateService` |
| The ballot: eligibility, polling hours, the ballot paper and vote in one transaction, and the lock on the election row | `service/BallotService`, `controller/BallotController`, `entity/BallotPaper`, `entity/Vote` |
| Add Testcontainers and the first integration test (Failsafe, `*IT.java`) | `voters-api/pom.xml`, `ElectionFlowIT.java` |
| CLI: `elections create\|delete`, `candidates add\|remove`, `ballot show\|vote` | `voters-cli/voters-cli.py` |

**Verification:** unit and integration tests, with status changes made by hand in the tests until phase 5.

## Phase 5: Election manager, Go (M)

| Task | Files |
|---|---|
| Create the Go module, with the shared `db`, `clock`, `lock` and `health` packages | `go/go.mod`, `go/internal/...` |
| Add the status changes, count, tie-break and lock handling (8.1) | `go/internal/elections`, `go/cmd/election-manager` |
| Add vacancy detection and fourth-Thursday by-elections (8.2, 8.3) | `go/internal/vacancies` |
| Add the Dockerfile, StatefulSet with 1 replica, health probe and kustomize wiring | `go/Dockerfile.election-manager`, `deploy/election-manager/`, `deploy/kind`, `deploy/eks` |
| Build the image | `bin/build-images.sh` |

**Verification:**
- Go tests, including the fourth-Thursday dates and running a status change twice with the same result.
- On kind:
  1. Schedule a by-election and vote through the API.
  2. Watch it open, close and be declared.
  3. Mark a sitting MP deceased in the voters UI, and check the vacancy and the by-election date.

## Phase 6: Parliament screen (M)

| Task | Files |
|---|---|
| Write `chamber.js`: the Westminster layout, filling party blocks, the Speaker, abstainers and vacant blocks, the 326 marker, keyboard focus and tooltips (11.3) | `static/js/chamber.js` |
| Build the `#/parliament` page: the summary line, as-of and compare controls in the URL, legend table, highlighting, side panel, members table, seats-over-time chart, refresh and animation | `static/js/app.js`, `static/css/app.css` |
| Add the navigation link | `static/js/app.js` |

**Verification:** in Chrome against kind:
- the 2024 totals, the government side, the Speaker and SF blocks;
- a vacancy appearing after phase 5's test;
- changing the date and comparison;
- keyboard navigation, the screen-reader label and the layout below 900 px.

## Phase 7: Voters UI, constituencies, elections and ballot (M)

| Task | Files |
|---|---|
| Constituencies: the member or vacancy column, filters and detail | `static/js/app.js` |
| Elections and contest pages, with results, share bars, turnout and change | same |
| The forms to create elections and add candidates (with a citizen search) | same |
| The ballot page | same |

**Verification:** in Chrome, as a national admin, a constituency admin and a citizen.

## Phase 8: Simulation engine core, Go (L)

| Task | Files |
|---|---|
| Add `cmd/sim-engine` with `--mode=manager\|worker` | `go/cmd/sim-engine` |
| Manager: the advisory lock, range planning balanced by population, `sim_shards` epochs, scaling the StatefulSet through the scale subresource (as in the prober's `internal/k8s`) | `go/internal/shard`, `go/internal/k8s`, `go/internal/manager` |
| Manager: daily task creation, waiting for tasks, retries, the steps that cross ranges (`sync_citizen_users`, `sim_events`), `processed_date`, the polling-day cap | `go/internal/manager` |
| Manager: the internal API (`/internal/status`, `/internal/reload`, `/internal/projection` as a placeholder) | `go/internal/manager/api.go` |
| Worker: finding its shard from the pod ordinal, claiming tasks with `SKIP LOCKED`, and empty task handlers | `go/internal/worker` |
| Deployment: the manager Deployment, worker StatefulSet without `replicas`, RBAC, Services and image | `deploy/sim/`, `go/Dockerfile.sim-engine` |

**Verification:** Go tests for planning (stable and balanced) and task claiming. On kind: daily processing keeps up at one day a minute, a change to the worker count resizes the StatefulSet and reassigns ranges at the next day boundary, and the polling-day cap applies.

## Phase 9: Simulator API, Java (M)

| Task | Files |
|---|---|
| Add a Spring Boot Maven module | `simulator/api/`, root `pom.xml` |
| Sign-in through `voters-api`'s `/api/auth/me`, with a 30-second cache and checks for the `simulator` scope | `simulator/api/.../security` |
| Clock, workers, config, elections forecast, events and exclusions endpoints, with validation (10.2) | `simulator/api/.../controller`, `service` |
| A client for the manager's internal API | `simulator/api/.../manager` |
| Deployment and Ingress paths (D14) | `deploy/sim/sim-api.yaml`, `deploy/api/voters-api.yaml` |

**Verification:** unit tests for validation and access. The rate, advance, pause and worker-count changes reach the manager on kind.

## Phase 10: Simulator UI, React (M)

| Task | Files |
|---|---|
| A Vite and React (JavaScript) app, built into `sim-api`'s static resources by the Maven frontend plugin | `simulator/ui/`, `simulator/api/pom.xml` |
| Pages: clock, workers, population (with the events chart), elections forecast editor (with projected seats and `chamber.js`), voting profile, exclusions (10.4) | `simulator/ui/src/` |

**Verification:** in Chrome as a national admin, and a citizen without `simulator` access is refused.

## Phase 11a: Nominations, simulated voting and forecasts (M)

| Task | Files |
|---|---|
| Nominations at the deadline: previous candidates, replacements, admins' nominations kept (9) | `go/internal/nominations` |
| The forecast model: baseline, uniform or proportional change, nation overrides, noise, parties not standing, spoilt share (10.7). The manager's `/internal/projection` uses it | `go/internal/forecast` |
| Polling-day voting: the hourly profile, the target curve, batched ballots with the lock on the election row, skipping excluded citizens and people who have already voted (10.5) | `go/internal/voting` |

**Verification:**
- Golden tests for projections.
- On kind:
  1. Configure a forecast in the simulator UI and check the projection.
  2. Kill a sitting MP.
  3. Check the by-election's nominations (the incumbent replaced), that ballots peak in the morning and evening, the declaration, and the parliament screen updating.

## Phase 11b: Population management (L)

| Task | Files |
|---|---|
| Births, deaths, registration at 18, marriages and divorces (within the range), moves (including to other ranges), immigrants, with addresses generated as the top-up loader does | `go/internal/population` |
| Daily counts written to the tasks, then `sim_events` | `go/internal/worker` |

**Verification:** tests for each rule, with a fixed seed. Run kind for a simulated year, then check that the counts are within 20% of the rates, users are synced, no voter or address is left orphaned, and `lagDays` stays at 0 with 100,000 citizens.

## Phase 12: Release and documentation (S)

| Task | Files |
|---|---|
| Version `voters-api` 0.1.0, and the new images at 0.1.0, built and pushed for both platforms | `bin/build-images.sh`, poms, Go version |
| The cluster repository's app versions and any new inputs, for kind and EKS (straight to `main`) | `aws-eks-voters` `local-cluster` and `target-cluster` `apps/inputs/apps.yaml` |
| A script to bring loaded databases up to date: the new tables, both loaders and `extras.sql` | `bin/load-elections.sh` |
| Documentation | `README.md`, `CLAUDE.md`, `voters-api/README.md`, `voters-cli/README.md`, `simulator/README.md`, `go/README.md`, `docs/spec/access-control.md`, `docs/AI/session_log.md` |

**Verification:** `check-elections.sh` on EKS, and one by-election run end to end there.

## Risks to the plan

| Risk | Mitigation |
|---|---|
| Ballot throughput at 1,000,000 or more voters on polling day | Measure in phase 11a. Use batched inserts (`COPY` from Go with pgx), more workers, and the polling-day cap. |
| Voter access queries with the candidate subquery | Measure in phase 3 on 100,000 citizens, using `EXISTS` on `candidates(citizen_id)`. |
| Three languages and four new images | Shared Go packages, one Go module, one `build-images.sh`. The simulator UI is bundled into `sim-api`, so it isn't a separate deployable. |
| The Speaker and abstainers make the parliament's arithmetic easy to get wrong | The rules are fixed in 11.1, with unit tests for 2024 and for a hung parliament in phase 3. |

---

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
| Human Oversight Record | v0.1 reviewed by Paul Carlton on 10 December 2026. v0.2 is unreviewed. |
| Personal Data Flag | No personal data. |
| Intended Audience | The voters project owner, for approval, and developers implementing it. |
| Known Limitations | Sizes are rough. Assumes the recommended options for the open decisions D12 to D15. |
| Confidentiality Classification | INTERNAL |
| Version | v0.2 |

### Input Document Register

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | docs/spec/elections.md v0.2 | Specification | Claude, with Paul Carlton | 10 December 2026 | Internal | The design this plan delivers. |
| IDR-002 | Review of v0.1 in this conversation | Conversation | Paul Carlton | 10 December 2026 | Internal | The architecture and scope changes. |
| IDR-003 | observability/synthetic/prober | Code File | pc-dae/observability | Undated | Internal | The manager, StatefulSet scaling and RBAC pattern reused in phase 8. |
| IDR-004 | voters repository sources, bin/ scripts, deploy/ manifests, CLAUDE.md | Code File | voters repository | 10 December 2026 | Internal | The files each task changes. |
