> **Classification:** Internal
> **Document Status:** Draft v0.1
> **Review Status:** Unreviewed AI output

# Aggregate statistics

How the voters API answers questions like "how many registered voters over 65 are there in Scotland?" or "which constituencies lost the most voters this quarter?" without listing citizens, for the chat bot's MCP server (#69) and the web UI. Added for [#70](https://github.com/pc-dae-voters/voters/issues/70), item 2 of [#66](https://github.com/pc-dae-voters/voters/issues/66).

## Endpoints

All three are read-only `GET`s, documented in the OpenAPI spec, `/v3/api-docs`, under the `Statistics` tag, with descriptions meant to be turned into MCP tool schemas.

| Path | Counts |
| --- | --- |
| `GET /api/statistics/citizens` | Citizens alive on `asOf` |
| `GET /api/statistics/voters` | Citizens alive and registered to vote on `asOf` |
| `GET /api/statistics/changes` | Births, deaths, registrations, moves in and out, removals, voters' deaths and the net change in registered voters between `from` and `to`, by constituency or nation |

`citizens` and `voters` take:

| Parameter | Values |
| --- | --- |
| `groupBy` | Up to two of `CONSTITUENCY`, `NATION`, `AGE_BAND`, `SEX`, `CITIZEN_STATUS`, `VOTER_STATUS`, comma separated. None gives one total |
| `asOf` | `yyyy-mm-dd`, the simulation's date, `sim_today()`, by default. Not after it |
| `constituencyId`, `nation`, `minAge`, `maxAge`, `sex` (`M`, `F`), `citizenStatus` (a `citizen_status` code), `voterStatus` (`NOT_REGISTERED`, `OPEN_REGISTER`, `EDITED_REGISTER`) | Filters, all optional |

The age bands are `0-17`, `18-24`, `25-34`, `35-44`, `45-54`, `55-64`, `65-74`, `75-84` and `85+`, in whole years on `asOf`. A null value in a row's `group` is unknown: citizens in no constituency, or with no birth record.

`changes` takes `from` (required), `to` (the simulation's date by default), `groupBy` (`CONSTITUENCY`, the default, or `NATION`), `constituencyId`, `nation`, `sort` (`GROUP`, `NET_VOTER_CHANGE_ASC` or `NET_VOTER_CHANGE_DESC`) and `limit` (1 to 2000). The constituencies that lost the most voters last quarter:

```bash
curl -s -H "$auth" "$api/statistics/changes?from=2026-10-01&to=2026-12-31&sort=NET_VOTER_CHANGE_ASC&limit=10" | jq
```

Every parameter is an enum or a typed value, there is no free-form query or SQL. A value that isn't valid, e.g. an unknown nation, is 400 Bad Request, with the valid values in the message.

## Which constituency a record is in

- A voter is in their registered address's constituency, as `VoterService.accessPolicy()`.
- A citizen is in their domicile's constituency, as `Domicile.citizenIn`, which `CitizenService.accessPolicy()` uses: their voter registration's address's constituency, or if they aren't registered, e.g. a child, their mother's registration's, or else their father's. `Domicile.citizenIn` puts a child whose parents live in different constituencies in both; the aggregates count each citizen once, in their mother's.
- A birth or death is in the citizen's domicile, a registration in its address's constituency, a move in both the constituency it left and the one it went to, and a removal in the constituency it left.

## Access control

The counts only include records in the constituencies the caller can read. They use the same access as listing citizens or voters, `AccessControl.access(user, resource, READ)`: `citizens` for citizen counts, births and deaths, `voters` for voter counts, registrations, moves and removals. So a constituency's officer gets their constituency's numbers, and a national role gets everything.

The access is applied in SQL by `security.AccessSql`, on the record's constituency id, the same rule as `AccessControl.restriction`:

| Access | SQL |
| --- | --- |
| National, nothing excluded | `TRUE` |
| National, some constituencies excluded | `(constituency_id IS NULL OR constituency_id NOT IN (:excluded))`, so records in no constituency are included, as `ResourcePolicy.unplaced` |
| Some constituencies | `constituency_id IN (:included)` |
| None, or only the caller's own records (`Access.own`) | Refused, 403 Forbidden. An aggregate of a citizen's own and their children's records isn't a statistic |

The constituency ids are bind parameters, never part of the SQL text. The condition is applied to each record before it is grouped, so a group's number never includes a record the caller can't read. A `constituencyId` filter on a constituency the caller can't read is 403 Forbidden, not 0. In `changes`, a count whose resource the caller can't read is null, e.g. a registrar, who can read citizens but not voters, gets births and deaths only. Refusals are counted in `voters_access_denied_total`.

Unlike the lists, the aggregates don't include candidates' public voter registrations (`ResourcePolicy.publicRecords`).

## The voter register's history

The `voters` table only holds each registration's current address, and a move overwrites it. So that moves can be counted, `db/voter-events.sql` adds `voter_events`, filled by the `voter_events` trigger in `db/extras.sql`, whoever changes the table: the API, the simulator or a loader.

| `event` | When | `event_date` | Constituencies |
| --- | --- | --- | --- |
| `REGISTERED` | A row is inserted | Its `registration_date` | `to_constituency_id` |
| `MOVED` | Its `address_id` changes | Its new `registration_date`, which the simulator sets to the day of the move, or else `sim_today()` | `from_constituency_id`, `to_constituency_id` |
| `REMOVED` | A row is deleted | `sim_today()` | `from_constituency_id` |

`bin/upgrade-db.sh` adds the table to a loaded database and fills it with a `REGISTERED` event for each registration on its `registration_date`. As a move resets that date, a voter who moved before then is recorded as registering on the day they moved, and earlier moves aren't known. Moves and registrations between two dates are exact only from the upgrade on.

## Past dates

`asOf` uses birth and death dates, and the register's history in `voter_events`:

- A citizen who has never been removed from the register was registered on `asOf` if they have a registration now whose `registration_date`, or earliest `REGISTERED` event, is by then.
- A citizen who has been removed, and maybe registered again, was registered on `asOf` if their last `REGISTERED` or `REMOVED` event dated by then, in the order they happened, is a registration. So a voter removed since `asOf` is still counted on `asOf`, in the constituency they were removed from, as `VOTER_STATUS` `EDITED_REGISTER`, as the register doesn't keep whether a removed voter was on the open register.
- A registration made again with a `registration_date` before its removal, e.g. a loader's, counts from that date, so between the removal and the new registration the voter is counted as registered.

It uses each registered person's current address, or a removed voter's last, so on a past date, someone who has moved since is counted where they live now. Use `changes` for the moves. `changes`' voters' deaths count the citizens who died in the period and were registered the day before they died, whether or not they were removed afterwards. A voter removed before they died isn't a voter's death. `removals` counts every removal, but the net change doesn't subtract the removal of a voter who had died by the day of the removal, as they left the register's count when they died. So the net change counts each voter who leaves once, whichever period their removal falls in.

## Limits and performance

- A count can be grouped by at most two groups, and a grouping that could give more than 2000 rows is refused, 400 Bad Request, before it runs: `CONSTITUENCY` can only be grouped with `SEX` or `VOTER_STATUS`, unless `constituencyId` is given. Each group's maximum is in `StatisticsGroup`.
- A query that runs longer than `voters.statistics.timeout`, `VOTERS_STATISTICS_TIMEOUT`, 30 seconds by default, is cancelled, 503 Service Unavailable.
- Each query runs with JIT off, as compiling it takes longer than it saves, and `work_mem` at `voters.statistics.work-mem`, `VOTERS_STATISTICS_WORK_MEM`, 32MB by default, for that transaction only.
- Each voter registration's constituency is worked out once, in a materialised CTE. When the result can only have a few constituencies, the `constituencyId` or `nation` filter's, or those of a caller without national access, the citizens registered or removed there or with a parent registered there are found first, by index, `idx_births_mother_id`, `idx_births_father_id` and the primary keys. Births and deaths between two dates use `idx_births_date` and `idx_citizen_died`, and events `idx_voter_events_date`.
- On a local PostgreSQL 14 with 1 million citizens, 750,000 registrations and 650 constituencies, through the API: national counts took about 5 seconds, a single constituency's about 1 to 2 seconds, and `changes` about 2 to 3 seconds. A national count reads every citizen, so it grows with the population.

## Metrics and spans

Each query is a Micrometer observation, `voters.statistics`, tagged with its kind only, `query` = `citizens`, `voters` or `changes`, and `error`. It gives the `voters_statistics_seconds` metric and, when tracing is on, a span named `statistics citizens`, `statistics voters` or `statistics changes`. Neither has a constituency's, citizen's or user's id. The JDBC spans have the SQL with placeholders, never the values.

## Document Provenance

| Field | Value |
|---|---|
| AI Involvement | Drafted |
| AI Model | Claude Opus 5.5 (claude-opus-5-5) |
| AI Platform | Claude Code, GitHub Actions agent (Anthropic) |
| Human Accountable | Paul Carlton |
| Date of Generation | 01 January 2027 |
| Document Status | Draft v0.1 |
| Review Status | Unreviewed AI output |
| Classification | Internal |
| Intended Audience and Distribution Scope | Developers and operators of the voters project, internal |
| Personal Data | No. The dataset is synthetic, and the endpoints only return counts. The metrics and spans have no citizen's, user's or constituency's id |
| Known Limitations | The timings are from a local PostgreSQL 14 with generated data, not the RDS database or the loaded dataset, whose size and `work_mem` differ. Moves before the upgrade that adds `voter_events` aren't known. Past dates use current addresses, or a removed voter's last, and count a removed voter as on the edited register. Not yet run on a cluster |

| Ref | Title | Type | Author/Source | Date | Classification | How Used |
|---|---|---|---|---|---|---|
| IDR-001 | Aggregate query endpoints in voters-api, with access control, issue #70 | GitHub issue | Claude agent, pc-dae-voters/voters | 01 January 2027 | Internal | The requirements |
| IDR-002 | Voter Applications AI integration, issue #66, and its comments | GitHub issue | Paul Carlton, Claude agent | 01 January 2027 | Internal | Why the endpoints are needed, and the MCP server (#69) that will use them |
| IDR-003 | The voters repository's code and schema: `AccessControl`, `AccessControlAspect`, `Domicile`, the services' access policies, `db/*.sql` and the simulator's population code | Code File | voters repository | 01 January 2027 | Internal | The access rules the aggregates follow, and how registrations and moves are written |
| IDR-004 | `EXPLAIN ANALYZE` of the queries on a generated database of 1 million citizens | Test output | Local PostgreSQL 14 in the agent's runner | 01 January 2027 | Internal | The query shapes and indexes, and the timings |
| IDR-005 | PostgreSQL, Spring JDBC, Micrometer Observation and springdoc documentation | AI Training Data / General Knowledge | Claude Opus 5.5 | 01 January 2027 | Public | How the libraries behave |
