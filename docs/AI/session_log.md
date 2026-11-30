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
