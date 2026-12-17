> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# The simulator UI and API

The simulator runs the voters population and its elections on a virtual clock, see [docs/spec/elections.md](../docs/spec/elections.md) section 10. This folder has its web UI and API, one image, `voters-sim-api`, deployed as the `sim-api` Deployment in [deploy/sim](../deploy/sim). The simulation itself is the Go [sim-engine](../go/README.md).

| Folder | |
| --- | --- |
| `ui/` | React 18 and Vite, JavaScript. It reuses the voters UI's stylesheet and chamber drawing, `chamber.js`, from `voters-api`'s static resources |
| `api/` | Spring Boot 3.4, Java 21, a module of the root `pom.xml`. It serves the built UI at `/simulator/` and the API at `/api/simulator/**` |
| `Dockerfile` | Builds the UI, then the API with the UI in its static resources |

## Using it

The UI is on the voters host, at `https://voters.<dnsSuffix>/simulator/`, e.g. `https://voters.kubernetes.local.internal/simulator/` on the kind cluster. It shares the voters UI's sign-in. Users need the `simulator` scope: `READ` to look, `UPDATE` to change anything. `admin` and `paul.carlton` have it.

| Page | |
| --- | --- |
| Clock | The virtual date and time, the rate, from real time to a day a minute, pausing, advancing to a date, and how far the daily processing lags behind |
| Workers | The number of workers, 1 to 32, and each one's constituencies, population and last task |
| Population | The rates of births, deaths, registration, marriages, divorces, moves and immigration, and the daily totals as a chart |
| Elections | Upcoming elections. Each has a forecast editor: turnout, national vote shares, nation overrides and the swing model, with the projected seats and chamber updating as the values change. A forecast is locked when polling day starts |
| Voting profile | The share of polling day's votes cast in each hour |
| Exclusions | Citizens the simulator never acts for, e.g. the test people, so they vote and live as you do |

The voters UI shows the effects: the parliament at `#/parliament`, elections, candidates and results, and each citizen's records.

## API

Every request needs the voters API's bearer token. `sim-api` checks it with the voters API's `GET /api/auth/me` and caches the answer for 30 seconds. `GET` needs `simulator` `READ`, anything else `UPDATE`. Errors are RFC 9457 problem details.

| Endpoint | |
| --- | --- |
| `GET /api/simulator/clock` | `{simNow, rate, effectiveRate, paused, processedDate, lagDays, cappedBy}` |
| `PUT /api/simulator/clock/rate` | `{rate}`, 1 to 1440 simulated minutes a minute, or `{preset}` |
| `PUT /api/simulator/clock/paused` | `{paused}` |
| `POST /api/simulator/clock/advance` | `{to}` or `{days}`, never backwards |
| `GET`, `PUT /api/simulator/workers` | The manager's status; `{count}` |
| `GET`, `PUT /api/simulator/config` | The settings in `sim_config`, checked against their ranges |
| `GET /api/simulator/elections` | Upcoming and open elections, with their forecasts |
| `GET`, `PUT /api/simulator/elections/{id}/forecast` | `PUT` is `409` once polling day has started |
| `POST /api/simulator/elections/{id}/projection` | Projected seats for the forecast in the body, without saving it |
| `GET /api/simulator/events?from=&to=` | Daily totals |
| `GET`, `POST`, `DELETE /api/simulator/exclusions` | |

After a change `sim-api` asks the sim manager to read the settings again, `POST /internal/reload`. The projection comes from the sim manager, so it uses the same forecast code as the workers' voting.

| Setting | Variable | Default |
| --- | --- | --- |
| `simulator.voters-api-url` | `VOTERS_API_URL` | `http://voters-api:8080` |
| `simulator.manager-url` | `SIM_MANAGER_URL` | `http://sim-manager:8080` |
| The database | `PGHOST`, `PGPORT`, `PGDATABASE`, `PGUSER`, `PGPASSWORD` | |

## Building and running

The UI needs Node 22. Without it locally, build it in a container. Vite writes it to `ui/dist`; copy it into the API's static resources, at `simulator/`, which git ignores, as the `Dockerfile` does:

```bash
docker run --rm -v "$PWD:/src" -w /src/simulator/ui node:22-alpine sh -c 'npm ci && npm run build'
rm -rf simulator/api/src/main/resources/static/simulator
cp -r simulator/ui/dist simulator/api/src/main/resources/static/simulator
mvn -pl simulator/api -am package
java -jar simulator/api/target/sim-api-*.jar --server.port=8082 --management.server.port=8083
```

Next to `voters-api`, which uses ports 8080 and 8081, run `sim-api` on other ports, as above. `npm run dev` serves the UI with Vite, proxying `/api/simulator` to `sim-api` on `localhost:8082` and the rest of `/api` to `voters-api` on `localhost:8080`, or `SIM_API` and `VOTERS_API`, see `ui/vite.config.js`.

### Health checks and metrics

The health checks and metrics are on the management port, `MANAGEMENT_PORT`, default 8081, which the Service and ingress don't expose: `/actuator/health/liveness` and `/actuator/health/readiness`, the pod's probes, and `/actuator/prometheus`, which the cluster's collector scrapes, from the pod's `prometheus.io` annotations. As well as the HTTP server's and client's requests, the JVM's and the database pool's metrics, it serves the virtual clock's: `sim_clock_time_seconds`, the simulated time, `sim_clock_rate`, `sim_clock_effective_rate`, `sim_clock_paused` and `sim_clock_lag_days`.

The image:

```bash
./bin/build-images.sh --images voters-sim-api
```

---

## Document Provenance

| Field | Value |
|---|---|
| AI Involvement | Drafted |
| AI Model | Claude Opus 5.5 (claude-opus-5-5) |
| AI Platform | Claude Code, VS Code extension (Anthropic) |
| Human Accountable | Paul Carlton |
| Date of Generation | 10 December 2026 |
| Document Status | DRAFT - REVIEWED BY AI |
| Human Oversight Record | Unreviewed |
| Personal Data Flag | No personal data. |
| Intended Audience | Developers and users of the voters simulator |
| Known Limitations | Describes release 0.1.0. |
| Confidentiality Classification | INTERNAL |
| Version | 0.1.0 |

| Ref | Document Title | Document Type | Author / Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | docs/spec/elections.md v0.2 | Specification | voters repository | 10 December 2026 | Internal | The behaviour described |
| IDR-002 | simulator/ sources | Code File | voters repository | 10 December 2026 | Internal | The pages, endpoints and settings |
