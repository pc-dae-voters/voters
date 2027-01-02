# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this repo is

Infrastructure + data pipeline for a synthetic UK voter register dataset, plus an optional Spring Boot REST API (`voters-api/`) to query and update it. It runs in two modes: a cloud "manager VM" mode (Terraform provisions DB + manager machine; loaders run on the manager against a `/data` bundle) and a local dev mode (Postgres via Docker Compose, loaders run against localhost).

## Commands

### Local dev database
```bash
cd voters-api && docker-compose up -d      # Postgres on localhost:5432, db=voters, user=postgres, password=password
```

### Schema
```bash
./bin/create-tables.sh --delete            # drop + recreate all tables, dependency-ordered
./bin/create-tables.sh --tables citizen,voters   # create/update specific tables only
```

### Data loading
```bash
./bin/load-data.sh
```
Orchestrates the Python loader pipeline in dependency order (constituencies → con-postcodes → names → places → address-places → addresses → synthetic-people → voters). Creates/reuses a venv at `.venv` and installs `db/requirements.txt`. Aborts on first loader failure. Expects input CSVs under `/data` (paths are hardcoded in the script, not env-configurable). Individual loaders can be run directly, e.g. `python3 db/load-synthetic-people.py --num-people 10000 --random-seed 12345`.

### API (voters-api/, Java 21 + Spring Boot 3.4.2 + Maven)
```bash
cd voters-api && mvn spring-boot:run                    # run from source
mvn clean package -DskipTests && java -jar target/voters-api-*.jar
mvn clean compile          # build only
mvn test                   # run tests
mvn clean test jacoco:report   # tests with coverage
./bin/build-run.sh          # sources infra/aws/db/db-env.sh, builds, runs against RDS
```
Unit tests are in `voters-api/src/test` (access control logic, JUnit 5 + AssertJ + Mockito); there are no database integration tests.
API runs on `http://localhost:8080`; Swagger UI at `/swagger-ui.html`, OpenAPI spec at `/v3/api-docs`. Health and metrics, `/actuator/health` and `/actuator/prometheus`, are on the management port, 8081, for both Spring apps, which no Service or ingress exposes; the Go binaries serve `/metrics` on 8080. The pods' `prometheus.io` annotations say where the cluster's collector scrapes them, and `bin/check-deploy.sh` checks them. Metric labels must only have a few values, never a citizen's, user's, constituency's or election's id. Tracing, off unless `TRACING_ENABLED` is true, sends OpenTelemetry spans with OTLP to `OTEL_EXPORTER_OTLP_ENDPOINT`: Micrometer Tracing in the Spring apps (`config/TracingConfig.java` decides what starts a trace), `go/internal/tracing` in the Go binaries; `deploy/tracing` sets it from the app's config, and the New Relic Java agent (`newrelic/`) is loaded only when `NEW_RELIC_AGENT_ENABLED` is true, see the README's Tracing section. Span names must have few values too, and spans never carry query arguments or a citizen's id. Requests carry `X-Request-ID` and `X-Correlation-ID`, which the apps log with the trace and span ids and pass on to the apps they call, `config/RequestIdFilter.java` in the Spring apps and `go/internal/requestid` in the Go binaries, see the README's Request, correlation and trace IDs section; in Go, log with the context, e.g. `log.InfoContext(ctx, …)`, so the ids are added.

### Go election manager and simulation engine (go/, Go 1.25, pgx v5)
```bash
cd go && go build ./... && go vet ./... && go test ./...   # tests need no database
```
See `go/README.md`. `cmd/voters-mcp` is a read-only MCP server over voters-api and sim-api (`internal/votersmcp`, the official MCP Go SDK, streamable HTTP on `/mcp`), which passes the caller's bearer token on and holds no credentials, `deploy/mcp`. `cmd/voters-chat` is the web UIs' chat service (`internal/chat`, `deploy/chat`, `/api/chat`, the UIs' `js/chat.js`): it runs Claude Code headless for each question with only voters-mcp's tools, every built-in tool off, the user's token, and only for users with `READ` in the chat scope; its image is `go/chat.Dockerfile`, which pins Claude Code's version, and CI's go job runs `go test -tags claudecode ./internal/chat/` with that version. It never logs a question or an answer. `simulator/` is the simulator's React UI (`simulator/ui`, Vite, needs Node 22, or build it in `node:22-alpine`) and Spring Boot API (`simulator/api`, a module of the root pom). Images: `./bin/build-images.sh [--images ...] [--restart]`, the tag is `voters-api/pom.xml`'s version.

### Cloud environment (AWS, via tofu-controller on an EKS cluster)
```bash
./bin/setup-aws.sh [--skip-data-upload --skip-data-load]   # waits for the infra, uploads ../data, loads it on the manager VM
./bin/load-status.sh [--follow]   # the load's progress: Terraform objects, row counts, admin user, the voters-load unit's log
./bin/teardown-aws.sh
./bin/mgr-ssh.sh          # SSH to the manager VM
./bin/db-query.sh         # inspect tables/counts/rows (needs a db env file, run it on the manager VM)
kubectl get terraform -n flux-system   # infra status, kubectl must use the EKS cluster, e.g. KUBECONFIG=~/.kube/eks-voters.yaml
```

## Architecture

- **`infra/aws/`** — Terraform root modules: `vpc`, `peering` (with the EKS cluster's VPC), `db` (RDS), `data-volume` (EBS) and `mgr-vm`, plus `modules/vpc` and `modules/rds`. They are applied by tofu-controller on the EKS cluster from the `Terraform` objects in `infra/aws/flux`, which the aws-eks-voters cluster repository deploys; settings come from the EKS cluster's `tf-config` ConfigMap and AWS access from its `tf-runner` Pod Identity role. Modules share outputs using `terraform_remote_state` on `voters-infra/<module>/terraform.tfstate`, and use a partial S3 backend configured by the `Terraform` objects. The manager VM is the execution environment for the pipeline — it mounts `/data` and runs `create-tables.sh` + `load-data.sh` there, keeping the DB network-private. Its cloud-init writes `infra/db/db-env.sh` exporting `PGHOST`/`PGPORT`/`PGDATABASE`/`PGUSER`/`PGPASSWORD`, which the bin/ scripts source.
- **`db/*.sql` + `db/load-*.py`** — SQL files are the canonical schema; `bin/create-tables.sh` reads a hardcoded `TABLE_DEPENDENCIES` map to apply them in the correct order (and to compute what to drop with `--delete`). Table names with hyphens (`"con-postcodes"`, `"citizen-changes"`) require quoted identifiers in SQL. The Python loaders are idempotent-ish generators/importers; they distinguish data-quality *warnings* from true *errors* and stop early after repeated true errors — treat repeated loader errors as a real data or schema problem, not noise.
- **`voters-api/`** — Spring Boot + Spring Data JPA on the same Postgres schema: `controller/` → `service/` → `repository/` (Spring Data interfaces) → `entity/` (JPA entities mapping 1:1 to the `db/*.sql` tables). Adding a field to a table means updating the `.sql` file, `create-tables.sh`'s dependency map if it's a new table, the JPA `entity/`, and the relevant loader in `db/` — these four tend to move together.
- **Access control** (`voters-api/.../security/`, design in `docs/spec/`) — every `/api/**` request needs a JWT bearer token from `POST /api/auth/login`. `AccessControlAspect` wraps every `CrudService` operation: it supplies `list`'s `access` argument (callers pass `null`, `list` fails closed without it) and checks get/create/update/delete, rolling back changes outside the user's access. A new resource needs an entry in `db/scopes.sql`'s `resources`, otherwise no role reaches it, and its service's `accessPolicy()` (how its records map to constituencies and citizens, see `service/Domicile`), otherwise its records are in no constituency and only national roles reach them. Extra service methods need `@AccessChecked`. Users, roles and scopes are the `users`, `roles` and `scopes` tables; `sync_citizen_users` in `db/users.sql` adds a user per living adult citizen.
- **Elections and the simulator** (design in `docs/spec/elections.md`) — `elections`, `contests`, `candidates`, `votes`/`ballot_papers` (secret ballot, no link between them), `vacancies`, `parties`, and the virtual clock: use `sim_now()`/`sim_today()` (`db/sim-clock.sql`), never `now()`, for anything simulated. `members_on(date)` in `db/extras.sql` is the parliament. The Go `election-manager` changes election status and calls by-elections; `sim-engine --mode=manager|worker` runs the population, nominations and polling-day voting by the forecast in `sim_election_settings`; `sim_config` holds the simulator's settings. New tables also go in `bin/upgrade-db.sh`'s `NEW_TABLES`, so loaded databases get them. `voter_events`, filled by `db/extras.sql`'s trigger on `voters`, is the register's history of registrations, moves and removals, which the voters table doesn't keep; the aggregate statistics, `service/AggregateStatisticsService` (design in `docs/spec/aggregates.md`), count from it and apply the access control in SQL with `security/AccessSql`.
- Cross-cutting scripts (`bin/create-tables.sh`, `bin/load-data.sh`) live above both `db/` and `infra/`, and are the integration point between schema, data, and infra — check them first when a table or column needs to change.

## Conventions

- **No session log**: don't keep a log of sessions or requests in the repo, the pull request description records what changed and why.
- **CI/CD**: `.github/workflows/cd.yaml` runs on a push to `main` or a pull request: it calls `ci.yaml`, the tests for the files a change touches, and only if they pass builds and pushes the affected images (`bin/ci-changes.sh` decides what is affected, `bin/ci-image-tag.sh` the tag). A pull request's push pushes `<version>-<branch>-<yymmdd-hhmmss>`, merging to `main` pushes the release, the version in `voters-api/pom.xml` (keep `simulator/api/pom.xml`'s the same), so set a new version for a release: `bin/ci-version-check.sh` fails a change to an image's files that doesn't raise it to the next patch, minor or major release, and CD skips a release tag that is already published. A release only pushes the images it changed, so each image's tag has its own variable in `deploy/`, e.g. `${votersApiImageTag:=${votersImageTag:=0.0.1}}`, for the cluster repository's per-image Flux image automation; `bin/check-deploy.sh` checks a new image gets one. A manual run of `CD` builds one image, with a tag given or the default. CI and the `changes` job run on the `pc-dae-voters-voters-runners` scale set, only the `images` job on `cd-pc-dae-voters-voters`, the one with the Docker Hub push token, keep it that way. The `RUNNER_PREFIX` Actions variable puts `<prefix>-` before both, e.g. `aws-` for the EKS cluster's, `local` or unset for none; every job's `runs-on` must use the same expression, `bin/ci-runs-on-test.sh` checks it. Run the same tests locally before pushing, see Commands. CI also runs `npm audit --audit-level=high` for `simulator/ui` and `tests/ui`, `tests/bin/*-test.sh`, `tests/db/*-test.py` and shellcheck for the loader scripts, `bin/check-deploy.sh` (kustomize, `flux envsubst --strict`, kubeconform) for `deploy/`, `bin/check-infra.sh` (`tofu fmt`, `tofu validate`, and that the manager VM ignores new AMIs) for `infra/aws/`, and actionlint for workflows. `voters-loader` has no data in it: the kind cluster's `voters-loader` Job mounts the data folder from the Mac through a PersistentVolume, and `bin/kind-load-data.sh` loads a subset of it, `bin/make-data-subset.sh`.
- Never commit `**/db-env.sh` or `loader.key` — these carry live credentials and are already gitignored.
- Treat the dataset as synthetic unless real data has explicitly been loaded into `/data`.
