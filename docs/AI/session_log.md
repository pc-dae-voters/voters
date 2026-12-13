# AI Session Log

## 2026-11-18 - Voters API CRUD, web UI, CLI and kind deployment (part 1)

**Request:** Enhance voters-api with CRUD operations for all voter, citizen and constituency data, a JavaScript front
end to navigate it, a command line client that uses the API, and deploy Postgres and the API with an ingress to a
kind cluster from an entry in the aws-eks-voters repository's local-cluster/apps/inputs/apps.yaml, instead of Docker
Compose.

**Response:** Rewrote the JPA entities to match db/*.sql, the previous mappings referenced columns that don't exist.
Added a generic CrudService/CrudController with paging, sorting and filters for every table, DTOs, problem detail
errors and /api/statistics. Constituencies are resolved from postcodes via con-postcodes, as the loaders leave
addresses.constituency_id NULL. Added a dependency-free web UI served at /, and voters-cli/voters-cli.py, a standard
library Python client. Fixed bin/create-tables.sh's table order, which failed on an empty database, and made it stop
on SQL errors. Added Dockerfiles for voters-api and voters-db, PostgreSQL with the schema, and
bin/kind-build-images.sh. Committed to a branch with a draft PR at the user's request, the kind manifests, apps.yaml
entry, tests and documentation are still to do.

**Files modified:** bin/create-tables.sh, bin/load-data.sh, bin/kind-build-images.sh, .dockerignore, db/Dockerfile,
db/docker-init.sh, voters-api/Dockerfile, voters-api/pom.xml, voters-api/src/main/** (entities, repositories, DTOs,
services, controllers, config, application.yml, static web UI), voters-cli/voters-cli.py, docs/AI/session_log.md

## 2026-11-30 - Voters on the kind cluster (part 2)

**Request:** Deploy the voters application to the kind cluster, from the aws-eks-voters cluster repository's
local-cluster/apps/inputs/apps.yaml, with a smaller database, fewer people, and PostgreSQL running in the kind cluster.
Also asked why target-cluster/apps/inputs/apps.yaml only has a debug pod and what drives the data loading.

**Response:** Explained that the EKS cluster only has the voters AWS infrastructure, via tofu-controller, and the
voters-debug pod, the API isn't deployed there, and that the data is loaded by bin/setup-aws.sh, run by hand, which
uploads ../data to the manager VM and runs the loaders over SSH. Added deploy/kind, a voters-db StatefulSet, voters-api
Deployment, Service and Ingress at voters.<dnsSuffix>, and a voters-loader Job, which runs bin/kind-load-data.sh, which
loads the data if the voters table is empty. Added the voters-loader image, db/loader.Dockerfile, with a subset of the
data, 5 address files, their postcodes and one in 200 GB names, created by bin/kind-build-images.sh. bin/load-data.sh
can run without git or a venv. The number of people is the app's votersPeople config, default 1000, read from its
config ConfigMap, a Flux substituted number would be an integer. Added the voters app to the cluster repository's
local-cluster/apps/inputs/apps.yaml, its password is the VOTERS_DB_PASSWORD environment variable. Tested by building the
images and deploying the substituted manifests to a temporary namespace on the kind cluster, 300 people loaded in about
30 seconds, the API and UI worked through the ingress, a second loader run skipped the load.

**Files modified:** bin/load-data.sh, bin/kind-build-images.sh, bin/kind-load-data.sh, db/loader.Dockerfile,
.dockerignore, deploy/kind/*, README.md, docs/AI/session_log.md; aws-eks-voters: local-cluster/apps/inputs/apps.yaml,
README.md

## 2026-11-30 - Voters API on the EKS cluster

**Request:** Deploy the voters application to the EKS cluster from the aws-eks-voters cluster repository's
target-cluster/apps/inputs/apps.yaml, which only had the voters-debug pod. The user chose Docker Hub for the images.

**Response:** Moved the API's manifests to deploy/api, used by deploy/kind and the new deploy/eks, which also deploys
the debug pod, as one voters app, two apps can't share the voters namespace. The API reads PGHOST, PGPORT, PGDATABASE,
PGUSER and PGPASSWORD from the voters-db secret, the kind overlay replaces them, its secret only has the password. The
ingress certificate is issued by cert-manager's local-ca-issuer. The debug Deployment is named voters-debug rather than
the app's name. bin/db-vault-secret.sh's default app is voters, setup-aws.sh prints the API's URL. Renamed
bin/kind-build-images.sh to bin/build-images.sh, adding --platform, a multi-platform build pushed by buildx, and
--images, and pushed voters-api:0.0.1 for linux/amd64 and linux/arm64 to docker.io/paulcarltondae. Replaced the
voters-debug app with the voters app in the cluster repository. Tested the kind overlay in a temporary namespace and
the EKS overlay with a server dry run on the kind cluster, the EKS cluster wasn't running.

**Files modified:** deploy/api/*, deploy/eks/kustomization.yaml, deploy/kind/kustomization.yaml, deploy/kind/README.md,
debug/deployment.yaml, debug/kustomization.yaml, bin/build-images.sh (was bin/kind-build-images.sh),
bin/db-vault-secret.sh, bin/setup-aws.sh, .dockerignore, db/Dockerfile, db/loader.Dockerfile, voters-api/Dockerfile,
README.md, docs/AI/session_log.md; aws-eks-voters: target-cluster/apps/inputs/apps.yaml,
local-cluster/apps/inputs/apps.yaml, README.md

## 2026-11-30 - Known database settings, password from apps.yaml, infrastructure from the app's branch

**Request:** Set the database's password from the cluster repository's apps.yaml, from a VOTERS_PGPASSWORD environment
variable, rather than copying the RDS generated password to Vault with bin/db-vault-secret.sh, use known values for
the other settings, with the user voters, and generate the cluster repository's voters-infra.yaml, so the
infrastructure uses the voters app's branch.

**Response:** The RDS module takes the password as a variable, db_username defaults to voters, and the db module adds
a voters-db.<ingress domain> CNAME to the EKS ingress domain's private hosted zone, using ingress_domain, the
cluster-config dnsSuffix. The voters-db Terraform object reads db_password from voters-tf-vars, an ExternalSecret of
the app's tf-vars secret, infra/aws/flux/tf-vars.yaml. mgr-vm's project_git_branch is the app's sourceBranch. The
API, debug pod and kind manifests use PGHOST voters-db, or voters-db.<ingress domain> on EKS, PGPORT 5432, PGDATABASE
and PGUSER voters, and the voters-db secret's PGPASSWORD. Removed debug/external-secret.yaml, the apps ResourceSet
creates the voters-db ExternalSecret, and bin/db-vault-secret.sh. The mac-k8s apps ResourceSet now creates an app's
infra GitRepository and Kustomization, the flux-system Vault policy can read apps/+/tf-vars and the tf-runner role
can add records to the ingress zone. Terraform isn't installed, so the modules weren't validated. Tested the kind
overlay in a temporary namespace.

**Files modified:** infra/aws/db/*.tf, infra/aws/modules/rds/*.tf, infra/aws/flux/db.yaml, mgr-vm.yaml,
kustomization.yaml, tf-vars.yaml, deploy/api/voters-api.yaml, deploy/eks/kustomization.yaml,
deploy/kind/kustomization.yaml, voters-db.yaml, voters-loader.yaml, README.md, debug/*, bin/db-vault-secret.sh
(deleted), bin/setup-aws.sh, README.md, docs/AI/session_log.md; aws-eks-voters: target-cluster/apps/inputs/apps.yaml,
local-cluster/apps/inputs/apps.yaml, target-cluster/flux/voters-infra.yaml (deleted), README.md; mac-k8s:
local-cluster/resourcesets/apps.yaml, bin/lib.sh, terraform/aws/eks/tf-runner.tf, README.md

## 2026-12-03 - Documentation for the CLI and using the API with curl

**Request:** There is no documentation on how to use the CLI or access the API with curl.

**Response:** Added voters-cli/README.md, which voters-cli.py's docstring already referred to: connecting to a local,
kind or EKS API, the commands, resources and filters, listing, creating, updating and deleting with examples, and
errors. Rewrote voters-api/README.md's endpoint, data model, pagination and error sections, which described the API
before the CRUD rewrite, e.g. /api/citizens/gender/{gender}, with the generic CRUD endpoints, each resource's filters
and writable and read-only fields, the extra endpoints, the page JSON, problem detail errors, the PG* settings, and a
new "Using the API with curl" section. Linked both from README.md. Checked the read-only CLI and curl examples against
the kind cluster's API; the create, update and delete examples weren't run, as writes to the cluster were not allowed.

**Files modified:** voters-cli/README.md (new), voters-api/README.md, README.md, docs/AI/session_log.md

## 2026-12-03 - Access control: users, roles, scopes, sign in and tokens

**Request:** Implement docs/spec/design.md's access control, aspect oriented access control in the Java code limiting
what's returned by identity and role, users, roles and scopes tables, every adult citizen a user with the password
password-<citizen id>, own and children's records for citizens, with a sign in screen for the web UI and tokens for
the CLI and API.

**Response:** Added db/roles.sql, scopes.sql (the design's groups, defining each scope's resources and operations,
so scopes can be added without code changes), users.sql (with sync_citizen_users, which adds living adult citizens
and removes the dead, bcrypt via pgcrypto) and auth-keys.sql, db/load-users.py, run by bin/load-data.sh, and
create-tables.sh's --no-dependencies to add them to a loaded database. The API's security package: Grants parses
users' contexts (the design's JSON isn't valid, documented the form used, the design's list form is accepted),
AccessControl works out a user's access per resource and operation, AccessControlAspect applies it to every
CrudService operation and @AccessChecked method, restricting lists in the query and rolling back changes outside the
user's access. Each service has an access policy; a citizen's domicile is their voter address, or their parents'.
JWT bearer tokens from POST /api/auth/login, revoked by a token version on password change or logout, signed with a
key in auth_keys or VOTERS_JWT_SECRET; /api/auth/me, /password, /logout; /api/users and /users/{id}/context
(GRANT/REVOKE per constituency); /api/access/scopes and /roles; statistics count only readable records; admin user
added at startup. Web UI sign in screen, account page, role editing, and only permitted sections and buttons shown.
voters-cli login, logout, whoami, passwd, access, grant, revoke and the users resource. 15 unit tests pass. Tested
end to end against a local copy of the kind database (citizens' own and children's records, constituency staff,
rollback of out of scope changes, registrars, locations, grant/revoke, death removing the user, token revocation,
the CLI, and the web UI in Chrome). Found and fixed token revocation within the same second as issue (switched from a
timestamp to a token version) and that GRANT-only users couldn't change roles (added the context endpoint). Not
deployed to kind or EKS; existing databases need the new tables, see the READMEs.

**Files modified:** db/roles.sql, db/scopes.sql, db/users.sql, db/auth-keys.sql, db/load-users.py (new),
bin/create-tables.sh, bin/load-data.sh, voters-api/pom.xml, application.yml, security/* (new), config/SecurityConfig.java,
controller/AuthController.java, AccessController.java, UserController.java (new), CrudController.java,
ApiExceptionHandler.java, service/CrudService.java and every service, Domicile.java, UserService.java (new),
StatisticsService.java, entity/User, Role, Scope, AuthKey, repositories, dto/* (new auth and user DTOs),
src/test/java/dae/pc/voters/security/* (new), static/index.html, js/app.js, css/app.css, voters-cli/voters-cli.py,
deploy/api/voters-api.yaml, docs/spec/access-control.md (new), README.md, voters-api/README.md, voters-cli/README.md,
deploy/kind/README.md, CLAUDE.md, docs/AI/session_log.md

## 2026-12-03 - Grants limited to held roles, test people, admin roles, loading users into a loaded database

**Request:** Users shouldn't be able to grant roles they don't hold. Can load-users.py be run without reloading, as
the data is already on the manager VM's volume? Push the changes and say who the admin user is. Add test people,
Paul Carlton, Paula Carlton and their daughter Olivia, with their addresses, births and marriage, to the data files,
always loaded, and make Paul and admin have every role nationally in every scope.

**Response:** Granting a role now needs the granter to hold its operations in that scope, nationally or in the
constituency (AccessControl.holds). The admin user is given every role nationally in every scope on each start. Added
../data/test-people.json and db/load-test-people.py, which is idempotent, keeping existing people found by name and
date of birth, adds places, addresses, missing postcode mappings, births with parents, the marriage, voter
registrations and users with known usernames, paul.carlton an administrator. load-data.sh runs it before
load-users.py; bin/load-users.sh adds the access tables if missing and runs both, without reloading data, and
setup-aws.sh --users-only uploads test-people.json and runs it on the manager VM. build-images.sh adds the test
people and their postcodes to the kind data subset. Assumed the 1992-06-06 marriage date, Paula's birth surname as
Carlton, Olivia born in Salisbury, and OX14 3UU for OX1 43UU. Tested on a copy of the kind database: the loads, a
second idempotent run, the admin's roles being updated on start, Paul signing in, and the grant limit. Committed and
pushed to feature/voters-api-crud-ui-cli.

**Files modified:** db/load-test-people.py, bin/load-users.sh (new), bin/load-data.sh, bin/setup-aws.sh,
bin/build-images.sh, voters-api security/AccessControl.java, AdminBootstrap.java, service/UserService.java,
AccessControlTest.java, docs/spec/access-control.md, README.md, voters-api/README.md, voters-cli/README.md,
deploy/kind/README.md, docs/AI/session_log.md; ../data/test-people.json (outside the repository)

## 2026-12-03 - Corrected test people details

**Request:** Paula's maiden name was Ryan, the marriage was on 23 August 1992, and Paul's Gillingham is in Kent.

**Response:** Updated ../data/test-people.json: Paula's birthSurname is Ryan, the marriage is 1992-08-23, and Paul's
birth place is Gillingham, Kent, a separate place, as the places table's Gillingham is both the Kent and Dorset towns.
load-test-people.py now corrects existing test people's birth records and marriages to the file's details, and
records a surname change on marriage as a citizen change, in load-synthetic-people.py's format. Tested on a copy of the
kind database, a first load and a reload after setting the old values. Pushed to feature/voters-api-crud-ui-cli.

**Files modified:** db/load-test-people.py, docs/spec/access-control.md, docs/AI/session_log.md;
../data/test-people.json (outside the repository)

## 2026-12-03 - Deployed 0.0.2 to kind and EKS, CLI wrapper, stale UI

**Request:** Commit and push the aws-eks-voters image tag change, update both clusters' databases with the new
tables and test users, add a bin script to run the CLI, and explain why the UI showed "Sign in to use the API"
rather than a sign in page.

**Response:** Pushed votersImageTag 0.0.2 to aws-eks-voters main. kind: reconciled Flux, the API, database and loader
rolled out 0.0.2, the loader skipped the loaded database, so ran bin/load-users.sh through a port forward, adding the
tables, the test people (citizens 1215 to 1217) and 731 users, restarted the API, which added admin, and checked
signing in as paul.carlton and olivia.carlton over https. EKS: Vault is sealed, so every SecretStore and Flux app is
blocked and the API is still 0.0.1, left unsealing, mac-k8s bin/vault-unseal.sh, to the user; ran
setup-aws.sh --users-only to add the tables and users to RDS. The UI message was the browser's heuristically cached
0.0.1 app.js, the 0.0.1 API sent no cache headers, 0.0.2's are no-cache, no-store, a hard reload showed the sign in
page. Added bin/voters-cli.sh, with --kind and --eks setting the API's URL and the cluster repository's CA.

**Files modified:** bin/voters-cli.sh (new), voters-cli/README.md, README.md, docs/AI/session_log.md;
aws-eks-voters: local-cluster/apps/inputs/apps.yaml, target-cluster/apps/inputs/apps.yaml

## 2026-12-03 - VOTERS_ADMIN_PASSWORD always wins, 0.0.3

**Request:** Set the admin user's password from VOTERS_ADMIN_PASSWORD in ~/.bash_creds.sh, make it always win, and
build 0.0.3.

**Response:** Added ADMIN_PASSWORD: ${VOTERS_ADMIN_PASSWORD} to the voters-db secret in both of aws-eks-voters'
apps.yaml, written to Vault by deploy-apps.sh. AdminBootstrap now resets the admin user's password to
VOTERS_ADMIN_PASSWORD on every start if it differs, revoking its tokens, and AuthService and UserService refuse to
change it through the API while it's set. Bumped voters-api to 0.0.3, the jar is referred to as voters-api-*.jar.
Tested on a local database: a restart with a new password, refusing changes, and keeping tokens when it's unchanged.
Built and pushed the 0.0.3 images.

**Files modified:** voters-api security/AdminBootstrap.java, AuthService.java, service/UserService.java, pom.xml,
deploy/api/voters-api.yaml, bin/build-run.sh, CLAUDE.md, voters-api/README.md, docs/spec/access-control.md,
docs/AI/session_log.md; aws-eks-voters: local-cluster/apps/inputs/apps.yaml, target-cluster/apps/inputs/apps.yaml

## 2026-12-03 - Versioned UI script URLs, sorting citizens by birth date, indexes, 0.0.4

**Request:** Make the web UI load the new script after an upgrade, and let citizens be sorted by the Born column.

**Response:** Maven filters static/index.html so its script and stylesheet URLs have the version, e.g.
js/app.js?v=0.0.4, so browsers that cached an old script load the new one. Citizen's birthDate is a Hibernate
@Formula from its birth record, so lists sort and page by it, and CitizenService uses it rather than a query per row.
Added db/indexes.sql, on births' citizen, father and mother, voters' address, marriages' partners and addresses'
postcode, used by the birth date sort and the access control lookups, run by create-tables.sh and load-users.sh.
Tested on a copy of the kind database. Built and pushed the 0.0.4 images, deployed them to kind and EKS and added
the indexes to both databases.

**Files modified:** db/indexes.sql (new), bin/create-tables.sh, bin/load-users.sh, voters-api/pom.xml,
entity/Citizen.java, service/CitizenService.java, static/index.html, static/js/app.js, docs/AI/session_log.md;
aws-eks-voters: local-cluster/apps/inputs/apps.yaml, target-cluster/apps/inputs/apps.yaml

## 2026-12-03 - Filter and sort voters, addresses and postcodes by place and constituency, 0.0.5

**Request:** Voters can't be sorted or filtered by postcode or constituency, addresses should be filtered and sorted
by place and constituency, and postcodes by constituency.

**Response:** Added place and constituency filters, part of the name, to voters and addresses, and constituency to
postcodes. Address and ConPostcode have a constituencyName @Formula so lists sort by it, the address's through
con_postcodes, a view of "con-postcodes", as Hibernate qualifies quoted names in formulas with the entity's alias.
db/indexes.sql became db/extras.sql, with the view. The UI's voters list sorts by name, address, postcode and
constituency, addresses by place and constituency, postcodes by constituency, and has the new filters. Tested on a
copy of the kind database. 0.0.4 was built but not deployed, superseded by 0.0.5, deployed to kind and EKS after
running db/extras.sql on both databases.

**Files modified:** db/extras.sql (was db/indexes.sql), bin/create-tables.sh, bin/load-users.sh, voters-api/pom.xml,
entity/Address.java, ConPostcode.java, repository/ConstituencyRepository.java, service/AddressService.java,
VoterService.java, PostcodeService.java, static/js/app.js, voters-cli/voters-cli.py, voters-api/README.md,
voters-cli/README.md, docs/AI/session_log.md; aws-eks-voters: local-cluster/apps/inputs/apps.yaml,
target-cluster/apps/inputs/apps.yaml

## 2026-12-03 - Filter by names, and by the record's own id and citizen id, 0.0.6

**Request:** Filter on full or partial names rather than other records' ids, in the UI and API, with an id filter for
the record's own id, and search by citizen id in the other lists too.

**Response:** Every list has an id filter, the record's own id. Added name filters: births by citizen, parent and place
names, marriages by either partner's name, record changes by the citizen's name, places by country name and users by
the citizen's name, joining voters, addresses and postcodes' place and constituency names. The UI's filter forms
use the names and citizen ID rather than other records' ids, which the API keeps for exact links, e.g. the related
lists. Tested on a copy of the kind database and in Chrome. Built 0.0.6, deployed to kind and EKS.

**Files modified:** service/CrudService.java, BirthService.java, MarriageService.java, CitizenChangeService.java,
PlaceService.java, UserService.java, voters-api/pom.xml, static/js/app.js, voters-cli/voters-cli.py,
voters-api/README.md, voters-cli/README.md, docs/AI/session_log.md; aws-eks-voters: local-cluster and target-cluster
apps/inputs/apps.yaml

## 2026-12-10 - Spec and plan for parliamentary elections and the simulator

**Request:** Design the enhancements in docs/spec/design.md, parliamentary elections, the 2024 results, sitting MPs,
the parliament, voting, a virtual clock and a population simulator, as a spec and implementation plan for approval.

**Response:** Wrote docs/spec/elections.md, the specification, with 11 decisions for approval and recommended options,
e.g. splitting elections into elections and contests, secret ballots, splitting the results' combined other candidates
so every majority matches, and running the simulator as a second deployment of the API's image. Wrote
docs/spec/elections-plan.md, eight phases. Checked the data: all 650 ONS IDs match parl_constituencies_2025.csv's
gss_code, the Northern Ireland constituencies have no postcodes, 83 constituencies have no addresses, 191 have under
100, and the results' party columns sum to the valid votes. No code changed.

**Files modified:** docs/spec/elections.md (new), docs/spec/elections-plan.md (new), docs/AI/session_log.md

## 2026-12-10 - Revised elections spec and plan after review

**Request:** Agreed D1 to D6. Simulated voting throughout polling day with a configurable profile, turnout and party
shares like Electoral Calculus's user poll. A new codebase: a Go election manager StatefulSet with no API, and a
simulator with a React UI, a Java API server and a Go manager and workers on ranges of constituencies, like
observability's synthetic prober. Real MP names and public candidate voter records are fine. Vacancies when an MP
dies, with a by-election on the fourth Thursday and the simulator nominating candidates. No gss_code column. The
parliament screen was missing.

**Response:** Rewrote docs/spec/elections.md as v0.2: the components, vacancies and by-elections, simulator nominations,
the sim-manager's ranges, daily tasks and scaling, polling-day voting by an hourly profile, election forecasts, and a
parliament section with its rules, API and screen. Four decisions are open, D12 to D15. Rewrote
docs/spec/elections-plan.md as twelve phases, the parliament screen its own phase. No code changed.

**Files modified:** docs/spec/elections.md, docs/spec/elections-plan.md, docs/AI/session_log.md

## 2026-12-10 - Elections, the parliament and the simulator, 0.1.0

**Request:** Agreed D1 to D15. Implement all the phases of docs/spec/elections-plan.md on the existing pull request
branch, deploy and test them on the kind cluster, and deploy them to the EKS cluster created with
`setup.sh --kind --target eks`, pushing the images to Docker Hub.

**Response:** Built the phases as committed on the branch: the virtual clock; the elections schema and the 2024 results;
the elections, parliament and ballot API; the Go election manager; the parliament screen with the Westminster
chamber; the elections pages and ballot in the voters UI; the simulation engine's manager and workers; the simulator
API and React UI; the forecast model, projections, nominations and polling-day voting; and the population changes.
Released 0.1.0: images in the kind registry and multi-platform on Docker Hub, the aws-eks-voters apps on 0.1.0.
Tested on kind end to end: a sitting MP's death, the vacancy, the by-election on the fourth Thursday, nominations,
voting through the day by the forecast, the declaration and the parliament. Testing found and fixed: the ranges weren't
planned on a new database; advancing the clock past a nomination deadline skipped nominations and voted before there
were candidates; a by-election that elected no one left the seat vacant for good and broke the next forecast; a
contest with no votes elected someone by lot. Loaded the full data into the new RDS database with bin/setup-aws.sh.
Added go/README.md and simulator/README.md, and updated the README, CLAUDE.md, deploy/kind/README.md,
access-control.md and the spec, v0.3, with implementation notes.

**Files modified:** db/, go/, simulator/, voters-api/, deploy/, bin/build-images.sh, bin/upgrade-db.sh, README.md,
CLAUDE.md, go/README.md, simulator/README.md, deploy/kind/README.md, docs/spec/elections.md,
docs/spec/access-control.md, docs/AI/session_log.md; aws-eks-voters: local-cluster and target-cluster
apps/inputs/apps.yaml

## 11 December 2026: EKS by-election test, release 0.1.1

Tested the by-election end to end on EKS. The first run's polls closed before any votes because advancing the clock
left processing behind on RDS (a db.t3.micro, 20 to 25 seconds a task). Fixed: the polling-day cap now holds the clock
at real time until the day before polling day is processed. Sped processing up about three times: upgrade-db sets
addresses' constituency_id from their postcodes and address_constituencies looks up the rest by index, instead of
joining all 1.7 million con-postcodes rows. Released 0.1.1 to kind and EKS. The rerun on EKS: nominations, voting,
declaration (CON, turnout 0.59), the vacancy filled and the parliament updated.

**Files modified:** go/internal/manager/manager.go, db/extras.sql, voters-api/pom.xml, simulator/api/pom.xml,
go/README.md, docs/spec/elections.md, docs/AI/session_log.md; aws-eks-voters: local-cluster and target-cluster
apps/inputs/apps.yaml

## 13 December 2026: Elections GUI, issue 6

**Request:** On the elections list the constituency column should sort, and the election creation form's constituency
field should accept a name, with a drop-down of matching constituencies as the user types, instead of an id.

**Response:** Added a sortable `constituencyName` formula to the `Election` entity (a by-election's constituency, empty
for a general election) and made the elections list's Constituency column sort on it. Added a `byName` option to
reference fields in the web UI: a text input with a datalist filled from `constituencies?q=`, which keeps the chosen
constituency's id in a hidden input and rejects text that isn't one of the suggestions. The elections form uses it.
Not run: the build and the UI weren't tested in this session, the tools to run them were not permitted.

**Files modified:** voters-api/src/main/java/dae/pc/voters/entity/Election.java,
voters-api/src/main/resources/static/js/app.js, docs/AI/session_log.md
