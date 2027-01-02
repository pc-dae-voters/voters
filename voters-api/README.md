> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# Voters API

A Spring Boot REST API and web UI to query and update the voter register: voters, citizens, constituencies, postcodes, addresses, places, births, marriages and the reference data. [voters-cli](../voters-cli/README.md) is a command line client for it.

Users sign in, and only see and change the records they have access to, see [Authentication and access](#authentication-and-access) and [docs/spec/access-control.md](../docs/spec/access-control.md).

## Technology Stack

- **Java 21**
- **Spring Boot 3.4.2**
- **Spring Data JPA**
- **PostgreSQL**
- **Maven**

## Getting Started

### Prerequisites

- Java 21 or higher
- Maven 3.6+
- PostgreSQL database

### Database Setup

1. Create a PostgreSQL database named `voters`
2. Run the database setup scripts in the `../db/` directory
3. Load the data using the scripts in the `../bin/` directory

#### Using Docker
For a consistent development environment, you can use the provided Docker Compose file to run a PostgreSQL database.

```bash
# From the voters-api directory
docker-compose up -d
```

This will start a PostgreSQL container with the correct database and credentials. You can then run the setup and data loading scripts against this container.

### Configuration

The database connection is set by the standard PostgreSQL environment variables, or the older `DB_*` ones:

| Variable | Default |
| --- | --- |
| `PGHOST` or `DB_HOST` | `localhost` |
| `PGPORT` or `DB_PORT` | `5432` |
| `PGDATABASE` or `DB_NAME` | `voters` |
| `PGUSER` or `DB_USERNAME` | `postgres` |
| `PGPASSWORD` or `DB_PASSWORD` | `password` |

Access control:

| Variable | Default | Description |
| --- | --- | --- |
| `VOTERS_ADMIN_USERNAME` | `admin` | The administrator added when the API starts, if it doesn't exist. If the database's tables don't exist yet, e.g. on the EKS cluster before the manager VM has created them, the API tries again every `VOTERS_BOOTSTRAP_RETRY` until they do |
| `VOTERS_BOOTSTRAP_RETRY` | `PT1M` | How often the API tries again to add the administrator, the reader and the simulator's user, if it couldn't, and keeps the reader's and the real people's passwords the same as the administrator's, an ISO 8601 duration |
| `VOTERS_ADMIN_PASSWORD` | A random password, logged | The administrator's password, and the reader's and the real people's. If it's set, it always wins: the API resets the administrator's password to it when it starts, and the reader's and the real people's to the administrator's within `VOTERS_BOOTSTRAP_RETRY`, signing them out everywhere, and refuses to change them through the API. If it isn't, the random password can be changed, and the reader's and the real people's are left as they are |
| `VOTERS_READER_USERNAME` | `reader` | The read-only user added when the API starts, with `READ` nationally in every scope, the chat's included, and nothing else, and the administrator's password |
| `VOTERS_JWT_SECRET` | The `auth_keys` table's newest key | The key tokens are signed with, at least 32 bytes, base64 or text |
| `VOTERS_TOKEN_TTL` | `PT8H` | How long tokens are valid for, an ISO 8601 duration |
| `VOTERS_MAX_TOKEN_TTL` | `P30D` | The longest a sign in can ask for |

The database needs the `roles`, `scopes`, `users` and `auth_keys` tables, which `bin/create-tables.sh` creates. `bin/load-data.sh` adds the test people, see [docs/spec/access-control.md](../docs/spec/access-control.md#test-people), and the citizens' users. To add them to a database that's already loaded, without reloading its data, `bin/load-users.sh` creates the tables, if they don't exist, and loads the test people, from `DATA_DIR/test-people.json`, default `/data`, and the users:

```bash
DATA_DIR=../data ./bin/load-users.sh
```

Set `VOTERS_ADMIN_PASSWORD`. If it isn't set, the administrator's password is in the log of the API pod that added it, it's only logged once:

```bash
kubectl logs -n voters deploy/voters-api | grep 'administrator user'
```

If that pod has gone, e.g. it was restarted with `kubectl rollout restart`, which Flux undoes by rolling the API out again, restart the API with `kubectl delete pod -n voters -l app=voters-api` in future. To set the administrator's password, sign in as another administrator, e.g. `paul.carlton`, and change it:

```bash
./bin/voters-cli.sh --kind login paul.carlton
./bin/voters-cli.sh --kind update users "$(./bin/voters-cli.sh --kind -o json list users -f q=admin | jq '.[] | select(.username == "admin") | .id')" --set password='<new password>'
```

On a cluster, `VOTERS_ADMIN_PASSWORD` and `VOTERS_JWT_SECRET` are the `voters-db` secret's optional `ADMIN_PASSWORD` and `JWT_SECRET`, see `deploy/api/voters-api.yaml`. The cluster repository's `apps.yaml` sets `ADMIN_PASSWORD` from the `VOTERS_ADMIN_PASSWORD` environment variable, which `deploy-apps.sh` writes to Vault. After changing it, run `deploy-apps.sh`, then restart the API, `kubectl delete pod -n voters -l app=voters-api`.

### Running the Application

```bash
# From the voters-api directory
mvn spring-boot:run

# Or build and run
mvn clean package
java -jar target/voters-api-*.jar
```

The API will be available at `http://localhost:8080`, the web UI at `http://localhost:8080/`, which asks you to sign in. On a kind or EKS cluster it is at `https://voters.<dnsSuffix>`, see [Using the API with curl](#using-the-api-with-curl).

### The web UI

The web UI, `src/main/resources/static`, never asks for an id. A field or list filter that refers to another record, e.g. a candidate's citizen or contest, is found by typing part of its name: the matches are listed with a summary that tells people with the same name apart, their date of birth for citizens. Hovering over a match, or moving to it with the arrow keys, shows its details, a citizen's address and constituency too, clicking it or pressing Enter chooses it, and double-clicking it opens its record in a new window. The form still gives the API the record's id. The search is `js/refsearch.js`, and which filter each resource is searched with and the details it shows are `PICK` in `js/app.js`. Its tests run in jsdom, `cd tests/ui && npm ci && npm test`, from the repository's root.

## Maven Coordinates

- **groupId:** `dae.pc`
- **artifactId:** `voter-management` (parent), `voters-api` (module)

## Authentication and access

Every request to `/api/**` needs a bearer token, except signing in. Sign in with `POST /api/auth/login`, and send the token in the `Authorization` header, `Bearer <token>`:

| Who | Username | Password |
| --- | --- | --- |
| Administrator | `admin` | `VOTERS_ADMIN_PASSWORD`, see [Configuration](#configuration) |
| Read-only user | `reader` | The administrator's, `VOTERS_ADMIN_PASSWORD`, or, if it isn't set, the administrator's random password when the API added the reader, which it logs |
| Test administrator, Paul Carlton, and the other real people | `paul.carlton`, see [the test people](../docs/spec/access-control.md#test-people) | The administrator's when `VOTERS_ADMIN_PASSWORD` is set, otherwise `password-<citizen id>` |
| Citizen aged 18 or over | Their citizen id, e.g. `115` | `password-<citizen id>`, e.g. `password-115`, until they change it |

| Method and path | Does |
| --- | --- |
| `POST /api/auth/login` | Signs in, `{"username", "password", "expiresInHours"}`, returns `{"token", "tokenType", "expiresAt", "user"}`. `expiresInHours` is optional, default 8, up to 30 days |
| `GET /api/auth/me` | The signed in user, their roles, and the operations they can perform on each resource |
| `POST /api/auth/password` | Changes your password, `{"currentPassword", "newPassword"}`, at least 8 characters, revokes your other tokens and returns a new one |
| `POST /api/auth/logout` | Revokes all your tokens, signing you out everywhere |
| `GET /api/access/scopes` | The scopes users can be given roles in, and the resources and operations each covers |
| `GET /api/access/roles` | The roles and the operations each allows |

What a user can do:

- **Citizens** can read their own, and their children under 18's, citizen record, birth record, marriages, voter registration and address, and the reference data, i.e. constituencies, countries, places, names and citizen statuses.
- **Staff** have roles, `READ`, `UPDATE`, `CREATE`, `DELETE`, `ADMIN`, `GRANT` or `REVOKE`, in scopes, `voters`, `registrars`, `locations`, `citizens` or `users`, nationally or per constituency, set in their user's `context`, e.g. `{"scopes": {"voters": {"national": "READ", "constituencies": [{"id": 218, "role": "ADMIN"}]}}}`.
- The **administrator**, and Paul Carlton, have every role nationally in every scope, Paul Carlton the `chat` scope's only if his entry in `test-people.json` says `"chat": true`.
- The **reader**, `reader`, has `READ` nationally in every scope, so it can read everything, and change nothing.
- The **chat**, the chat service, is only for users with `READ` in the `chat` scope: the reader, the administrator, and the real people whose entry in `test-people.json` says `"chat": true`. `GET /api/auth/me`'s `permissions` has `"chat": ["READ"]` for them.
- Users with `GRANT` can only grant roles they hold themselves.

Lists only return the records you can read, and `/api/statistics` only counts them. See [docs/spec/access-control.md](../docs/spec/access-control.md) for the scopes, which records are in which constituency, and how access is checked.

## API Endpoints

Every resource has the same operations, `/api/<resource>`:

| Method and path | Does | Success |
| --- | --- | --- |
| `GET /api/<resource>?page=0&size=20&sort=<property>,asc&<filter>=<value>` | A page of records | `200 OK` |
| `GET /api/<resource>/{id}` | A record | `200 OK` |
| `POST /api/<resource>` | Creates a record, returns it with its id | `201 Created` |
| `PUT /api/<resource>/{id}` | Replaces a record's writable fields, returns it | `200 OK` |
| `DELETE /api/<resource>/{id}` | Deletes a record | `204 No Content` |

The resources, their list filters and fields. Read-only fields, e.g. the names of referenced records, are returned but ignored on `POST` and `PUT`:

| Resource | Filters | Writable fields | Read-only fields |
| --- | --- | --- | --- |
| `voters` | `q`, words in the voter's name, `citizenId`, `postcode`, the start of the postcode, `place`, part of the place's name, `constituency`, part of the constituency's name, `openRegister` | `citizenId`*, `addressId`*, `openRegister`, default `false`, `registrationDate`, default today | `id`, `citizenName`, `address`, `postcode`, `placeName`, `constituencyId`, `constituencyName` |
| `citizens` | `q`, words in the name, `firstName`, `surname`, `gender`, `statusCode`, `alive` | `statusId` or `statusCode`, `firstNameId` or `firstName`, `surnameId` or `surname`, `gender`, `M` or `F`, `died` | `id`, `statusDescription`, `birthDate`, `voterId` |
| `constituencies` | `q`, part of the name or code, `nation`, `region` | `code`, `name`*, `tla`, `nation`, `region`, `ctype`, `area` | `id` |
| `postcodes` | `q`, the start of the postcode, `constituency`, part of the constituency's name, `conCode` | `postcode`*, the id, `conCode`* | `constituencyId`, `constituencyName` |
| `addresses` | `q`, part of the address, `postcode`, `place`, part of the place's name, `constituency`, part of the constituency's name | `address`*, `postcode`*, `placeId`, `constituencyId`, `countryId` | `id`, `placeName`, `constituencyName`, `countryName` |
| `places` | `q`, part of the name, `country`, part of the country's name | `name`*, `countryId` | `id`, `countryName` |
| `countries` | `q`, part of the name | `name`* | `id` |
| `births` | `q`, words in the citizen's name, `citizenId`, `parent`, words in either parent's name, `parentId`, either parent, `place`, part of the place's name | `citizenId`, `date`*, `firstNameId` or `firstName`, `surnameId` or `surname`, `gender`, `placeId`, `fatherId`, `motherId` | `id`, `citizenName`, `placeName`, `fatherName`, `motherName` |
| `marriages` | `q`, words in either partner's name, `citizenId`, either partner, `current`, `true` if not divorced | `partner1Id`*, `partner2Id`*, `marriedDate`*, `divorcedDate` | `id`, `partner1Name`, `partner2Name` |
| `citizen-changes` | `q`, words in the citizen's name, `citizenId` | `citizenId`*, `changeDate`*, `details`, a JSON object | `id`, `citizenName` |
| `first-names` | `q`, part of the name, `gender` | `name`*, `gender` | `id` |
| `surnames` | `q`, part of the name | `name`* | `id` |
| `citizen-statuses` | | `code`*, `description` | `id` |
| `users` | `q`, part of the username, `name`, words in the citizen's name, `citizenId` | `username`, default the citizen's id, `citizenId`, `password`, write-only, required to create, kept if not given, `context`, the user's roles | `id`, `citizenName` |

\* required.

- Filters are combined with AND, absent or blank ones are ignored. Text filters are case insensitive, words in a name match the start or middle of the first name or surname, e.g. `jo smi` matches John Smith.
- Every resource also has an `id` filter, the record's own id, e.g. `/api/citizens?id=115`.
- A citizen's records can be found by their citizen id, `citizenId`, as well as their name. The ids of the other records a record refers to are filters too, for exact links, which the web UI's related lists use: voters' `addressId`, `placeId` and `constituencyId`, addresses' `placeId` and `constituencyId`, places' `countryId`, and births' `fatherId`, `motherId` and `placeId`.
- A citizen's or birth's name can be given by name rather than id, a name that doesn't exist is added. A status can be given by its code, `A` Active, `B` British Citizen, `N` Naturalized or `F` Foreign National.
- Postcodes are stored in upper case without spaces, e.g. `SW1A2AA`. The API normalises the postcodes you give, in filters and in a postcode's id, so `sw1a 2aa` is the same postcode.
- An address's constituency is its `constituencyId`, or, as the loaders leave that unset, its postcode's constituency.
- Dates are `yyyy-mm-dd`.

The other endpoints:

| Method and path | Does |
| --- | --- |
| `GET /api/statistics` | The number of records in each table, voters on the open register, and living, male and female citizens |
| `GET /api/statistics/citizens?groupBy=NATION,AGE_BAND&asOf=&constituencyId=&nation=&minAge=&maxAge=&sex=&citizenStatus=&voterStatus=` | Counts of citizens alive on a date, grouped by up to two of `CONSTITUENCY`, `NATION`, `AGE_BAND`, `SEX`, `CITIZEN_STATUS` and `VOTER_STATUS`, in the constituencies you can read, see [docs/spec/aggregates.md](../docs/spec/aggregates.md) |
| `GET /api/statistics/voters?...` | The same for citizens registered to vote, e.g. `?nation=Scotland&minAge=65` |
| `GET /api/statistics/changes?from=&to=&groupBy=CONSTITUENCY&sort=NET_VOTER_CHANGE_ASC&limit=10` | Births, deaths, registrations, moves in and out, removals and the net change in registered voters between two dates, by constituency or nation |
| `GET /api/voters/citizen/{citizenId}` | A citizen's voter registration |
| `PUT /api/voters/{id}/open-register?onOpenRegister=true` | Adds a voter to, or removes them from, the open register |
| `PUT /api/citizens/{id}/deceased?deathDate=yyyy-mm-dd` | Records a citizen's death |
| `GET /api/constituencies/nations` | The constituencies' nations |
| `GET /api/constituencies/regions` | The constituencies' regions |
| `PUT /api/users/{id}/context` | Replaces a user's roles, the body is the context. Needs `GRANT` to add roles and `REVOKE` to remove them, but not `UPDATE` |

Related records are found with the filters, e.g. a citizen's birth, marriages, changes and children with `/api/births?citizenId=`, `/api/marriages?citizenId=`, `/api/citizen-changes?citizenId=` and `/api/births?parentId=`, and a constituency's voters, addresses and postcodes with `/api/voters?constituencyId=`, `/api/addresses?constituencyId=` and `/api/postcodes?conCode=`.

### Pagination and sorting

| Parameter | Description |
| --- | --- |
| `page` | The page, from 0, default 0 |
| `size` | The page size, default 20, maximum 500 |
| `sort` | `<property>` or `<property>,asc` or `<property>,desc`, a field of the resource's records, or of the records it refers to, e.g. `address.postcode` for voters, repeatable, default `id` |

Sort properties that aren't the record's own fields:

| Resource | Sort by | Property |
| --- | --- | --- |
| `voters` | Name, surname | `citizen.surname.name` |
| `voters` | Address, postcode, place | `address.address`, `address.postcode`, `address.place.name` |
| `voters` | Constituency | `address.constituencyName` |
| `citizens` | Born | `birthDate` |
| `addresses` | Place, constituency | `place.name`, `constituencyName` |
| `postcodes` | Constituency | `constituencyName` |

A list returns the page's records in `content`, and the page's details in `page`:

```json
{
  "content": [
    {
      "id": 70,
      "citizenId": 115,
      "citizenName": "Vidette Farrales",
      "addressId": 2405,
      "address": "87 Springfield Road",
      "postcode": "BB112JB",
      "placeName": "Burnley",
      "constituencyId": 218,
      "constituencyName": "Burnley",
      "openRegister": true,
      "registrationDate": "2026-10-29"
    }
  ],
  "page": { "size": 1, "number": 0, "totalElements": 728, "totalPages": 728 }
}
```

### Errors

Errors are [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details, whose `detail` says what is wrong:

```json
{"type":"about:blank","title":"Not Found","status":404,"detail":"Citizen 999999999 not found","instance":"/api/citizens/999999999"}
```

| Status | When |
| --- | --- |
| `400 Bad Request` | A missing required field, an invalid value, filter or sort property, or a referenced record that doesn't exist |
| `401 Unauthorized` | No token, an expired or revoked token, or a wrong username or password |
| `403 Forbidden` | You can read the record, but don't have access to the operation, or the change would put the record outside your access |
| `404 Not Found` | The record doesn't exist, or you can't read it |
| `409 Conflict` | The database rejected the change, e.g. deleting a citizen who is registered to vote, or a duplicate postcode |

## Using the API with curl

Set the API's URL, and for a cluster the CA certificate that signed its certificate, the cluster repository's `resources/CA.cer`:

```bash
# Local
api=http://localhost:8080/api
# kind cluster, see ../deploy/kind/README.md
api=https://voters.kubernetes.local.internal/api
export CURL_CA_BUNDLE=~/go/src/github.com/pc-dae-gitops/aws-eks-voters/resources/CA.cer
# EKS cluster
api=https://voters.<ingress domain>/api
```

`CURL_CA_BUNDLE` sets curl's CA certificates, or use `--cacert <file>` on each command, or `-k` to not verify the certificate. `jq` formats the JSON.

Sign in, the password is read without showing it, and keep the token's header in `auth`:

```bash
read -rp 'Username: ' user; read -rsp 'Password: ' password; echo
token=$(jq -n --arg u "$user" --arg p "$password" '{username: $u, password: $p}' |
  curl -s -X POST $api/auth/login -H 'Content-Type: application/json' -d @- | jq -r .token)
unset password
auth="Authorization: Bearer $token"
curl -s -H "$auth" $api/auth/me | jq '{username, name, permissions}'
```

The token is valid for 8 hours, add `"expiresInHours"` to the login request for longer, up to 30 days, e.g. for a script. When it expires, or is revoked, the API returns `401 Unauthorized`, sign in again. To sign out everywhere, revoking all your tokens:

```bash
curl -s -w '%{http_code}\n' -X POST -H "$auth" $api/auth/logout
```

### Queries

```bash
curl -s -H "$auth" $api/statistics | jq

# Constituencies whose name or code contains bristol
curl -s -H "$auth" "$api/constituencies?q=bristol" | jq '.content[] | {id, name, region}'

# A constituency's voters on the open register, the most recently registered first
curl -s -H "$auth" "$api/voters?constituencyId=218&openRegister=true&sort=registrationDate,desc&size=50" | jq '.content'

# Living citizens called Smith, and how many there are
curl -s -H "$auth" "$api/citizens?surname=smith&alive=true" | jq '.page.totalElements'

# A postcode's constituency, URL encode the space or leave it out
curl -s -H "$auth" "$api/postcodes/BB11%202JB" | jq
curl -s -H "$auth" "$api/voters?postcode=BB112JB" | jq '.content[] | {citizenName, address}'

# A citizen, their voter registration, birth and marriages
curl -s -H "$auth" $api/citizens/115 | jq
curl -s -H "$auth" $api/voters/citizen/115 | jq
curl -s -H "$auth" "$api/births?citizenId=115" | jq '.content'
curl -s -H "$auth" "$api/marriages?citizenId=115" | jq '.content'
```

To fetch every page, loop until the last page:

```bash
page=0
while :; do
  res=$(curl -s -H "$auth" "$api/voters?constituencyId=218&size=500&page=$page")
  echo "$res" | jq -c '.content[]'
  [ $((page + 1)) -ge $(echo "$res" | jq '.page.totalPages') ] && break
  page=$((page + 1))
done
```

### Changes

`POST` and `PUT` take a JSON body, with `Content-Type: application/json`. `-i` shows the status line, `-w '%{http_code}\n'` just the status.

```bash
# Create a citizen, the response has their id
curl -s -H "$auth" -X POST $api/citizens -H 'Content-Type: application/json' \
  -d '{"firstName": "Ada", "surname": "Lovelace", "gender": "F", "statusCode": "B"}' | jq

# Register them to vote
curl -s -H "$auth" -X POST $api/voters -H 'Content-Type: application/json' \
  -d '{"citizenId": 1215, "addressId": 2405, "openRegister": true}' | jq

# Record a change of name
curl -s -H "$auth" -X POST $api/citizen-changes -H 'Content-Type: application/json' \
  -d '{"citizenId": 1215, "changeDate": "2026-06-01", "details": {"type": "surname_change", "from": "Lovelace", "to": "King"}}' | jq

# Take a voter off the open register, and record a death
curl -s -H "$auth" -X PUT "$api/voters/70/open-register?onOpenRegister=false" | jq
curl -s -H "$auth" -X PUT "$api/citizens/1215/deceased?deathDate=2026-12-01" | jq

# Delete a voter registration
curl -s -H "$auth" -w '%{http_code}\n' -X DELETE $api/voters/70
```

`PUT` replaces all of a record's writable fields, a field left out is cleared or set to its default. To change some fields, read the record, change them and send it back, the read-only fields are ignored:

```bash
curl -s -H "$auth" $api/citizens/1215 | jq '.surname = "King" | .surnameId = null' |
  curl -s -H "$auth" -X PUT $api/citizens/1215 -H 'Content-Type: application/json' -d @- | jq
```

Changes you don't have access to return `403 Forbidden`, e.g. a voters manager for one constituency moving a voter to an address in another.

To give a user roles, with the `GRANT` role in the `users` scope, replace their context, the whole of it:

```bash
curl -s -H "$auth" -X PUT $api/users/548/context -H 'Content-Type: application/json' \
  -d '{"scopes": {"voters": {"constituencies": [{"id": 218, "role": "UPDATE"}]}}}' | jq
```

A citizen's or birth's name or status is taken from its name or code if given, in preference to its id. So, to change one by id, also clear its name or code, e.g. `.surnameId = 6627 | .surname = null`. [voters-cli](../voters-cli/README.md)'s `update` command does this for you.

## API Documentation

With the inclusion of `springdoc-openapi`, the API documentation is automatically generated.

- **Swagger UI**: `http://localhost:8080/swagger-ui.html`, which can also send requests, sign in with `POST /api/auth/login` and give the token to its Authorize button
- **OpenAPI 3.0 Spec (JSON)**: `http://localhost:8080/v3/api-docs`

## Health checks and metrics

These are on the management port, `MANAGEMENT_PORT`, default 8081, not 8080, so the Service and ingress don't expose them:

- `GET /actuator/health` - Application health status
- `GET /actuator/health/liveness` and `GET /actuator/health/readiness` - Kubernetes probes
- `GET /actuator/info` - Application information
- `GET /actuator/metrics` - Application metrics, as JSON, needs a token
- `GET /actuator/prometheus` - The metrics in the Prometheus format, which the cluster's collector scrapes, from the pod's `prometheus.io` annotations

As well as Spring Boot's, e.g. `http_server_requests_seconds` by URI template, the JVM's and `hikaricp_connections_*`, the API serves its own. Their labels only ever have a few values, never a citizen's, user's, constituency's or election's id:

| Metric | Labels | What |
| --- | --- | --- |
| `voters_auth_logins_total` | `outcome`: `success`, `bad_password`, `unknown_user` | Sign ins |
| `voters_auth_tokens_rejected_total` | `reason`: `expired`, `revoked`, `user_gone`, `no_user`, `invalid` | Bearer tokens refused |
| `voters_access_denied_total` | `resource`, `operation` | Operations the access control refused, 403 |
| `voters_records_changed_total` | `resource`, `operation` | Records created, changed or deleted, e.g. births, deaths, moves |
| `voters_votes_cast_total` | | Votes committed |
| `voters_votes_refused_total` | `reason`: `polls_closed`, `not_eligible`, `already_voted`, `not_a_candidate` | Votes refused |
| `voters_user_sync_seconds`, `voters_user_sync_users_total`, `voters_user_sync_failures_total` | `action`: `added`, `removed` | The daily sync of the citizens' users |
| `voters_admin_bootstrap_done` | | 1 once the administrator and the simulator's users exist |

## Development

### Building
```bash
mvn clean compile
```

### Testing
```bash
mvn test
```

### Running Tests with Coverage
```bash
mvn clean test jacoco:report
```

## Database Schema

The API's entities map to the tables in `../db/*.sql`:

| Resource | Table |
| --- | --- |
| `voters` | `voters` |
| `citizens` | `citizen` |
| `constituencies` | `constituencies` |
| `postcodes` | `"con-postcodes"` |
| `addresses` | `addresses` |
| `places` | `places` |
| `countries` | `countries` |
| `births` | `births` |
| `marriages` | `marriages` |
| `citizen-changes` | `"citizen-changes"` |
| `first-names` | `first_names` |
| `surnames` | `surnames` |
| `citizen-statuses` | `citizen_status` |
| `users` | `users`, with `roles`, `scopes` and `auth_keys` |
