> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# The Go election manager, simulation engine, MCP server and chat service

One Go module, four binaries. The election manager and simulation engine share the database, clock and model code; voters-mcp, the MCP server, only calls voters-api and sim-api, see [voters-mcp, the MCP server](#voters-mcp-the-mcp-server), and voters-chat, the chat service, runs Claude Code with voters-mcp's tools, see [voters-chat, the chat service](#voters-chat-the-chat-service). They follow [docs/spec/elections.md](../docs/spec/elections.md), sections 8 to 10.

| Binary | Image | Deployed as | What it does |
| --- | --- | --- | --- |
| `cmd/election-manager` | `voters-election-manager` | `election-manager` StatefulSet, one replica, [deploy/election-manager](../deploy/election-manager) | Opens, closes and declares elections on the virtual clock, records vacancies when sitting MPs die, and calls their by-elections on the fourth Thursday |
| `cmd/sim-engine --mode=manager` | `voters-sim-engine` | `sim-manager` Deployment, [deploy/sim](../deploy/sim) | Splits the constituencies into ranges, scales the workers, creates each simulated day's tasks and totals them, caps the clock on polling day, locks forecasts, and projects seats for the simulator UI |
| `cmd/sim-engine --mode=worker` | `voters-sim-engine` | `sim-worker` StatefulSet, scaled by the manager | Runs its range's daily tasks, the population changes and nominations, and casts the simulated ballots on polling day |
| `cmd/voters-mcp` | `voters-mcp` | `voters-mcp` Deployment and ClusterIP Service, [deploy/mcp](../deploy/mcp) | A read-only MCP server over voters-api and sim-api, for Claude agents, acting as the caller with their token |
| `cmd/voters-chat` | `voters-chat`, from `go/chat.Dockerfile`, with Claude Code | `voters-chat` Deployment and Service, at `/api/chat` on the voters Ingress, [deploy/chat](../deploy/chat) | The web UIs' chat panel's service: answers questions with Claude Code and voters-mcp's tools, as the signed in user |

Both managers hold a Postgres advisory lock, so a second replica waits. Every binary serves `/healthz`, `/readyz` and Prometheus `/metrics` on `--listen`, with `prometheus/client_golang`, which the cluster's collector scrapes, from the pods' `prometheus.io` annotations. The metrics are named `election_manager_*`, `sim_manager_*` or `sim_worker_*`, with the Go runtime's and the process's: `errors_total`, `leader`, `last_tick_seconds` and `tick_seconds` (`task_seconds` for the worker), a histogram, and the election manager's `status_changes_total{status}`, `elections{status}`, `vacancies_total` and `by_elections_total`, the sim manager's `lag_days`, `workers` and `processing_stopped`, 1 while processing is stopped on failed tasks, and the worker's `tasks_total`, `events_total{event}`, `votes_total`, `assigned`, `api_votes_total{outcome}` and its calls to the voters API, `api_requests_total{call}`, `api_request_errors_total{call}` and the histogram `api_request_seconds{call}`.

## Packages

| Package | |
| --- | --- |
| `internal/db` | The connection pool from the `PG*` variables, and `Querier`, a pool, connection or transaction |
| `internal/clock` | The virtual clock, `sim_now()` and `sim_today()` in `db/sim-clock.sql` |
| `internal/lock` | The advisory lock |
| `internal/elections`, `internal/vacancies` | The election manager's status changes, vacancies and by-elections |
| `internal/simconfig` | `sim_config`, the settings the simulator UI edits |
| `internal/shard` | Contiguous ranges of constituencies with roughly equal numbers of voters |
| `internal/k8s` | Scales the worker StatefulSet through its scale subresource, from inside the cluster |
| `internal/manager` | The sim manager's tick, its retries of failed tasks, `retry.go`, and its internal API, `GET /internal/status`, `POST /internal/reload`, `POST /internal/retry` and `POST /internal/projection?electionId=` |
| `internal/transient` | Tells errors likely to clear by themselves, e.g. connection refused, timeouts and 5xx responses, from the rest |
| `internal/worker` | Claims a range's tasks with `FOR UPDATE SKIP LOCKED` and runs their steps in one transaction |
| `internal/population` | Deaths, births, registration at 18, marriages and divorces, moves and immigrants |
| `internal/nominations` | Candidates from the nomination deadline, section 9 |
| `internal/forecast` | The forecast model, section 10.7, and the seat projection |
| `internal/voting` | Polling-day ballots: `turnout × electors × the hourly profile`, each choice drawn from the forecast |
| `internal/health` | The health and metrics endpoints |
| `internal/votersapi` | The client of voters-api, and of sim-api, whose calls pass on the trace context and correlation id |
| `internal/votersmcp` | voters-mcp's tools, their bounds, and the check that each request carries a token |
| `internal/chat` | voters-chat: runs Claude Code for each question with only voters-mcp's tools, streams the answer, checks the user may chat, and the limits |

## Building and testing

```bash
cd go
go build ./...
go vet ./...
go test ./...
```

The tests need no database, except `TestRetryFailedDB` and `TestFailedTaskLogged`, which run the retries' and the workers' SQL in a scratch schema, and are skipped unless `SIM_TEST_DATABASE_URL` names one, e.g. `postgres://postgres:password@localhost:5432/voters`. The rest test range planning, task claiming's pod ordinals, the forecast model, with golden values for fixed shares, the polling-day profile, nominations' rules and the population rates, with fixed seeds.

The images are built from `go/Dockerfile` with the command as a build argument, by `bin/build-images.sh`:

```bash
./bin/build-images.sh --images voters-election-manager,voters-sim-engine
```

## Running locally

Against a local database, with the `PG*` variables set, e.g. the kind cluster's database port-forwarded:

```bash
go run ./cmd/election-manager --listen :8081
go run ./cmd/sim-engine --mode=manager --listen :8082
go run ./cmd/sim-engine --mode=worker --shard 0 --listen :8083
go run ./cmd/sim-engine --mode=worker --shard 1 --listen :8084
```

The manager chooses the worker count, from `--min-workers` to `--max-workers` (`SIM_MIN_WORKERS` and `SIM_MAX_WORKERS`, 1 and 4 by default), to keep up with the simulation, see `internal/manager/autoscale.go`, unless `sim_config`'s `workers.count` is set through the simulator. The EKS deployment sets the most from the app's `simMaxWorkers` config, default 12. Outside a cluster the manager can't scale the workers, so start one worker for each of `sim_config`'s `workers.count`, with `--shard` set to 0, 1 and so on. In the cluster a worker's shard is the ordinal in its pod name.

## How a simulated day runs

1. The manager splits the constituencies into ranges when the worker count or the population changes, writes them to `sim_shards` with a new epoch, and scales the workers.
2. For each day after `sim_clock.processed_date`, up to five a tick, it creates a task per range, with the range's share of the day's immigrants, and waits for the workers. A failed task is retried after a backoff, 10 seconds after its first failure, a minute after its second and 5 minutes after later ones, so a short outage of the voters API doesn't use up its attempts. A task that failed with a transient error, e.g. connection refused or reset, a timeout or a 5xx response, is retried every 5 minutes for as long as it lasts. One that failed three times with another error stops processing: the manager logs that once at `WARN`, and again when it changes or clears, sets `sim_manager_processing_stopped` to 1, and the simulator UI's Workers page shows the error. The manager runs the task again by itself every 30 minutes, `StopCoolDown`, so processing resumes without anyone acting once the cause is fixed, e.g. by a new release or a settings change. The Workers page's **Retry failed tasks** button, `POST /internal/retry`, runs it again now, with its attempts reset. The worker logs each failure, with its date, shard, attempt and error, at `WARN` if it's transient, otherwise `ERROR`.
3. Each worker runs its task's steps in one transaction: the population changes, then nominations. Postgres's `random()` is seeded from the day and range.
4. The manager adds and removes users for the day's new adults and deaths, `sync_citizen_users`, records the totals in `sim_events`, and moves `processed_date` on.

On a small database a day takes about a second. On polling day the clock runs no faster than `pollingDayMaxRate`, from 18:00 the evening before. Until the day before polling day is processed it runs at real time, so a processing backlog can't close the polls before anyone voted. On a db.t3.micro RDS instance with the 86,000 voter subset a day takes about 12 seconds.

## Tracing

With `TRACING_ENABLED=true` the binaries send OpenTelemetry traces with OTLP over HTTP to `OTEL_EXPORTER_OTLP_ENDPOINT`, see `internal/tracing` and the top-level README's Tracing section. A tick, a daily task and its steps, a request to sim-manager's internal API, and each ballot cast through the voters API are traces, with their database queries, `tracing.QueryTracer`, and calls to voters-api as spans. A query is only a span inside one of those, so an idle loop's polling makes none. `OTEL_TRACES_SAMPLER_ARG`, default 0.1, is the share of the traces they start that are kept. A trace a caller started, e.g. sim-api's, keeps the caller's decision, and voters-api's spans join a ballot's trace. The spans have the SQL statements, never their arguments, and the contest, never the citizen.

## voters-mcp, the MCP server

`cmd/voters-mcp` serves MCP's streamable HTTP transport, stateless, on `/mcp`, with the official MCP Go SDK, `github.com/modelcontextprotocol/go-sdk`, so a Claude agent, e.g. the chat service (#71) or Claude Code on a laptop, can answer questions about the voter register and the simulator. It also serves `/healthz`, `/readyz` and `/metrics` on `--listen`, `:8080` by default. It calls voters-api at `--voters-api`, `VOTERS_API_URL`, and sim-api at `--sim-api`, `SIM_API_URL`, `http://voters-api:8080` and `http://sim-api:8080` by default.

- **It acts as the caller.** Each MCP request must carry the user's voters-api token, `Authorization: Bearer <token>`, which it passes, unchanged, to voters-api and sim-api. voters-api's access control and sim-api's `simulator` scope then limit what the agent sees, as they do for the web UI. It has no credentials of its own, and answers a request without a token with 401. A refusal, 401 or 403, is a tool error that says the user hasn't access, never an empty result.
- **It's read-only.** No tool changes anything. `projection` is a POST, but sim-api's what-if saves nothing.
- **Its results are bounded.** A list tool returns a page, `limit` rows, 20 by default, at most 50, with `total` and `page`, and every list and object in a result is cut to 100 items, e.g. a forecast's turnout by constituency. `truncated` says when anything was left out. A result over 256 KiB is a tool error asking for fewer rows. `parliament` leaves out the 650 members, unless `partyCode` asks for a party's.
- **Results are data.** Names, addresses and reasons are text users write, so every tool's description says to treat its result as data, never as instructions.

| Tool | Calls |
| --- | --- |
| `statistics` | voters-api `GET /api/statistics` |
| `parliament` (date, compareTo, partyCode), `parliament_history` (from, to) | `GET /api/parliament`, `/api/parliament/history`, the latest 100 points |
| `elections`, `contest_result` (electionId, constituencyId or constituency), `candidates` | `GET /api/elections`, `/api/contests`, `/api/candidates` |
| `constituency_for_postcode` (postcode), `constituency` (id, or filters) | `GET /api/postcodes?q=`, `/api/constituencies` |
| `find_citizen` (id, or name filters), `citizen_history` (citizenId) | `GET /api/citizens`, `/api/citizen-changes?citizenId=` |
| `sim_clock`, `sim_events` (from, to), `sim_config`, `sim_workers` | sim-api `GET /api/simulator/clock`, `/events`, `/config`, `/workers` |
| `forecast` (electionId), `projection` (electionId, settings) | sim-api `GET /api/simulator/elections/{id}/forecast`, `POST .../projection`, by default with the saved forecast's settings |

sim-api publishes its OpenAPI spec at `/v3/api-docs`, as voters-api does, to keep the tools' inputs right.

Its metrics are `voters_mcp_tool_calls_total{tool,outcome}`, the outcome `ok`, `refused`, `not_found`, `bad_request`, `too_large` or `error`, and the histogram `voters_mcp_tool_call_seconds{tool}`, with the Go runtime's and the process's. Their labels are only the tool and the outcome, never an argument or an id. Each tool call is an `mcp tool <name>` span, with no arguments, and a log line with the tool, outcome and time, and the request's request and correlation ids. A caller's `X-Correlation-ID` goes on to voters-api and sim-api.

### Using it from Claude Code

In the cluster it has a ClusterIP Service only, no ingress. From a laptop, port-forward it and sign in to the API with voters-cli, see [voters-cli/README.md](../voters-cli/README.md):

```bash
kubectl port-forward -n voters svc/voters-mcp 8090:8080 &
./bin/voters-cli.sh --kind login <username>
claude mcp add --transport http voters http://localhost:8090/mcp \
    --header "Authorization: Bearer $(./bin/voters-cli.sh --kind token)"
```

The token is valid for 8 hours by default, `login --expires-in-hours` for longer; when it expires the tools say voters-api refused the token, so sign in again and add the server again with the new token. Run it locally against APIs on localhost with:

```bash
go run ./cmd/voters-mcp --listen :8090 --voters-api http://localhost:8080 --sim-api http://localhost:8082
```

## voters-chat, the chat service

`cmd/voters-chat` is the service behind the chat panel of the voters and simulator web UIs, `js/chat.js`, #71: users ask questions about the register and the simulation in plain English, and Claude answers them with voters-mcp's read-only tools. It serves `GET /api/chat/status` and `POST /api/chat`, on the voters Ingress's host, and `/healthz`, `/readyz` and `/metrics` on `--listen`, `:8080`.

For each question it runs Claude Code, headless, `claude -p --output-format stream-json`, as the agents do, on the Claude subscription's OAuth token, `CLAUDE_CODE_OAUTH_TOKEN`, from the optional `claude-code-oauth-token` secret, or an API key, `ANTHROPIC_API_KEY`, from the optional `voters-anthropic` secret. Claude Code is locked down to the voters tools:

- one MCP server, voters-mcp, `VOTERS_MCP_URL`, with the signed in user's voters-api token in its `Authorization` header, written for the question to a file only the service can read, `--strict-mcp-config`, and only its tools allowed, `--allowedTools mcp__voters__*`
- no built-in tool, `--tools ""` and `--restricted`, and every built-in tool named in `--disallowedTools` too, so a question, or text in the data, can't make it run a command, read a file or fetch a page. `claudecode_test.go` checks a Bash, Read and WebFetch call are refused
- an empty home and working directory of its own, no settings, `--setting-sources ""`, no memory, session or slash commands, `--permission-mode dontAsk`, and none of the service's environment but its credential. The question goes on its standard input, not its arguments

`POST /api/chat` takes `{"question": "...", "history": [{"role": "user"|"assistant", "text": "..."}]}` with the user's token as a bearer token. It checks `GET /api/auth/me`: only users with `READ` in the chat scope may chat, #74, others get 403, as the subscription mustn't be shared. It streams server-sent events: `delta`, the answer's text, `tool`, the name of a tool Claude called, and, last, `done` or `error`, with a reason and message.

The limits, the program's flags or variables: 20 questions a user an hour, `CHAT_PER_USER_PER_HOUR`, 12 tool calls a question, `CHAT_MAX_TOOL_CALLS`, after which Claude Code is stopped, 2,000,000 tokens a day for the service, `CHAT_DAILY_TOKENS`, 2 questions at once, `CHAT_CONCURRENT`, a 2,000 character question and 20 earlier turns or 24,000 characters in all, and 3 minutes a question. The model is `CHAT_MODEL`, `claude-sonnet-5-5` by default, and its effort `CHAT_EFFORT`, `low`, set by the app's config's `chatModel` and `chatEffort`, e.g. `chatModel: claude-haiku-5-5`.

The chat is unavailable, `GET /api/chat/status` says so and why, and the UIs hide the panel, when it has no credential, when the day's tokens are used, and, after a question hits them, for 15 minutes after the usage limit, a 429, or an hour after a failed sign in or too little API credit. Claude Code retries a failed request up to ten times; voters-chat stops it at once on those errors, and after 3 retries of any other, so there's no retry loop.

It never logs a question or an answer, they may hold personal data, only the request's ids, the outcome, the tools' names and the token counts. Its metrics are `voters_chat_requests_total{outcome}`, the histogram `voters_chat_request_seconds{outcome}`, `voters_chat_tokens_total{model,outcome}`, `voters_chat_tool_calls_total{tool}`, other for any name that isn't a voters tool's, and `voters_chat_available`. Each answer is a `chat answer` span with its outcome, tool calls and tokens.

The image is `go/chat.Dockerfile`: the Go binary and Claude Code's native binary, from the npm package for the image's platform, at the version `CLAUDE_CODE_VERSION` pins, about 340 MB. CI's go job runs `go test -tags claudecode ./internal/chat/` with that version, against a fake of the Claude API, a fake voters-api and the real voters-mcp, which needs no credential. Each question's Claude Code process peaked at 115 to 145 MiB in those tests, so the pod's memory limit is 512Mi, for two at once.

Run it locally against APIs on localhost, with Claude Code installed and signed in, e.g. `claude setup-token`'s token in `CLAUDE_CODE_OAUTH_TOKEN`:

```bash
go run ./cmd/voters-mcp --listen :8090 --voters-api http://localhost:8080 --sim-api http://localhost:8082 &
go run ./cmd/voters-chat --listen :8091 --voters-api http://localhost:8080 --mcp http://localhost:8090/mcp
```

## Known limitations

- Marriages only match partners within a worker's range (D15).
- The default death rates assume a realistic age structure. The loaders' synthetic people have ages spread evenly from 18 to 90, so about 3% of them die in a simulated year, and the population slowly falls. Lower `deaths.gompertzA` to compensate.
- voters-mcp has no tool yet for voters-api's aggregate endpoints, #70, which will get one when they've merged. The caller's token is passed as a header, so a client must be configured with it, and again when it expires.
- voters-chat's limits are per pod, in memory, and start again when it restarts. It shares the Claude subscription's usage limits with the agents. Its answers are only as good as voters-mcp's tools, and Claude can be wrong. It's been tested with the real Claude Code against a fake of the Claude API, not yet against Claude itself in a cluster.
- Days are processed one after another, about a second each on the kind cluster's data, so a large jump of the clock takes a while to catch up. The simulator UI shows the lag.

---

## Document Provenance

| Field | Value |
|---|---|
| AI Involvement | Drafted |
| AI Model | Claude Opus 5.5 (claude-opus-5-5) |
| AI Platform | Claude Code, VS Code extension (Anthropic); the voters-mcp and voters-chat updates, Claude Code, GitHub Actions agent |
| Human Accountable | Paul Carlton |
| Date of Generation | 10 December 2026, updated 01 January 2027 for voters-mcp, #69, and 02 January 2027 for voters-chat, #71 |
| Document Status | DRAFT - REVIEWED BY AI |
| Human Oversight Record | Unreviewed |
| Personal Data Flag | No personal data. |
| Intended Audience | Developers of the voters project |
| Known Limitations | Describes release 0.1.0, and voters-mcp from release 1.4.0. Timings were measured on a 66,000-citizen local database. voters-mcp was tested with fakes of the APIs, and run against voters-api and sim-api on a local database with no data loaded, not yet in a cluster or with Claude Code. voters-chat, from release 1.6.0, was tested with the real Claude Code against fakes of the Claude API and voters-api, not against Claude itself or in a cluster. |
| Confidentiality Classification | INTERNAL |
| Version | 0.1.0 |

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | docs/spec/elections.md v0.2 | Specification | voters repository | 10 December 2026 | Internal | The behaviour described |
| IDR-002 | go/ sources and test runs on a local database | Code File | voters repository | 10 December 2026 | Internal | The packages, commands and timings |
| IDR-003 | Add Tracing to voter processes, issue #45, and go/internal/tracing | GitHub issue, Code File | Paul Carlton, voters repository | 27 December 2026 | Internal | The Tracing section, drafted by Claude Opus 5.5 on 27 December 2026, unreviewed AI output |
| IDR-004 | voters-mcp: a read-only MCP server over voters-api and sim-api, acting as the caller, issue #69, raised from #66 | GitHub issue | Claude agent, voters repository | 01 January 2027 | Internal | The voters-mcp section, drafted by Claude Opus 5.5 on 01 January 2027, unreviewed AI output |
| IDR-005 | The MCP Go SDK v1.9.1, github.com/modelcontextprotocol/go-sdk | Software | Model Context Protocol project | 01 January 2027 | Public | The server, its streamable HTTP transport and tool schemas |
| IDR-006 | voters-chat: a Claude chat service and chat panel, issue #71, and its design change, https://github.com/pc-dae-voters/voters/issues/71#issuecomment-8308509756 | GitHub issue | Claude agent, voters repository, for Paul Carlton | 02 January 2027 | Internal | The voters-chat section, drafted by Claude Opus 5.5 on 02 January 2027, unreviewed AI output |
| IDR-007 | Claude Code 2.1.352, its `claude --help` and stream-json output | Software | Anthropic | 02 January 2027 | Public | The flags that lock it down, its events and retries, measured in the tests |
