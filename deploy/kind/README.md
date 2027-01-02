> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# Voters on a kind cluster

The manifests in this folder deploy the voters database, API and web UI, the election manager and the simulator to a kind cluster created by the [mac-k8s](https://github.com/pc-dae-gitops/mac-k8s) scripts, with a subset of the data, as the `voters` app in the [aws-eks-voters](https://github.com/pc-dae-gitops/aws-eks-voters) cluster repository's `local-cluster/apps/inputs/apps.yaml`.

| Object | Image | Description |
| --- | --- | --- |
| `voters-db` StatefulSet and Service | `voters-db`, `db/Dockerfile` | PostgreSQL 16, the tables are created from `db/*.sql` when its data volume is first initialised |
| `voters-api` Deployment, Service and Ingress | `voters-api`, `voters-api/Dockerfile` | The API and web UI at `https://voters.<dnsSuffix>`, e.g. `https://voters.kubernetes.local.internal`, from `deploy/api`, which the EKS cluster's `deploy/eks` uses too |
| `voters-loader` Job, `voters-data` PersistentVolumeClaim and `<namespace>-voters-data` PersistentVolume | `voters-loader`, `db/loader.Dockerfile` | If the `voters` table is empty, makes a subset of the data folder mounted from your machine, `bin/make-data-subset.sh`, and runs `bin/load-data.sh` with it, see `bin/kind-load-data.sh` and [The data](#the-data). If the data is already loaded it brings the schema up to date and loads the elections, `bin/load-elections.sh` |
| `election-manager` StatefulSet | `voters-election-manager`, `go/Dockerfile` | Opens, closes and declares elections, and calls by-elections, from `deploy/election-manager`, see [go/README.md](../../go/README.md) |
| `sim-manager` Deployment and `sim-worker` StatefulSet | `voters-sim-engine`, `go/Dockerfile` | The simulation, from `deploy/sim`. The manager scales the workers to the simulator's worker count, default 2 |
| `sim-api` Deployment and Service | `voters-sim-api`, `simulator/Dockerfile` | The simulator UI and API at `https://voters.<dnsSuffix>/simulator/`, from `deploy/sim`, see [simulator/README.md](../../simulator/README.md) |
| `voters-mcp` Deployment and ClusterIP Service | `voters-mcp`, `go/Dockerfile` | The read-only MCP server over voters-api and sim-api, for Claude agents, from `deploy/mcp`, reached with `kubectl port-forward`, see [go/README.md](../../go/README.md#voters-mcp-the-mcp-server) |
| `voters-chat` Deployment and Service | `voters-chat`, `go/chat.Dockerfile` | The web UIs' chat panel's service, at `https://voters.<dnsSuffix>/api/chat`, from `deploy/chat`: Claude Code with voters-mcp's tools, on the optional `claude-code-oauth-token` secret's `CLAUDE_CODE_OAUTH_TOKEN`, or `voters-anthropic`'s `ANTHROPIC_API_KEY`. Without either the chat is unavailable and hidden, see [go/README.md](../../go/README.md#voters-chat-the-chat-service) |

## Images

CD pushes the images to Docker Hub, `docker.io/paulcarltondae`, see the repository's [README](../../README.md): merging to `main` pushes the release, tagged with the `voters-api` version in `voters-api/pom.xml`. To use them, set the app's `votersRegistry` to `docker.io/paulcarltondae` and `votersImageTag` to the release.

A release only pushes the images it changed, unless it raises the version, which rebuilds them all, so an image can be at an earlier release than the others. Each image has its own tag setting, which defaults to `votersImageTag`: `votersApiImageTag`, `votersDbImageTag`, `votersLoaderImageTag`, `votersElectionManagerImageTag`, `votersSimEngineImageTag` (the simulation manager and workers), `votersSimApiImageTag`, `votersMcpImageTag` and `votersChatImageTag`. This lets the cluster repository's Flux image automation raise each image's tag when that image is released, with one image policy and setter per image. `bin/check-deploy.sh` checks every image's tag follows its own setting.

Or build them and push them to the kind cluster's local registry, `localhost:5001`, the default `votersRegistry`, e.g. to try a change before pushing it:

```bash
./bin/build-images.sh
```

The image tag is the `voters-api` version in `voters-api/pom.xml`. `--restart` deletes the pods that use the built images, so they start with them; not `kubectl rollout restart`, which Flux undoes. `--images` builds some of them, e.g. `--images voters-sim-engine --restart`.

A new tag recreates the `voters-loader` Job, which brings a loaded database's schema up to date. The StatefulSets, `voters-db`, `election-manager` and `sim-worker`, use `podManagementPolicy: Parallel`, so a new tag replaces a pod stuck pulling an image that wasn't pushed, e.g. `ImagePullBackOff`. With the default, `OrderedReady`, the rolling update waits for ever for the stuck pod to be Ready, and you have to delete it. The policy can't be changed on an existing StatefulSet, so `voters-db` and `election-manager` have the `kustomize.toolkit.fluxcd.io/force: enabled` annotation: Flux deletes and recreates them when it, or another field that can't be changed, changes. The database's volume, `data-voters-db-0`, is kept, a StatefulSet's PersistentVolumeClaims aren't deleted with it.

## The data

The `voters-loader` image has no data. The Job reads the data folder on your machine, the folder `bin/setup-aws.sh` uploads to the manager VM, e.g. `../data`, where it is, read only:

1. A kind extra mounts the folder on every kind node at `/var/local-host-data`, when `kind-cluster.sh` creates the cluster, see the cluster repository's README. Docker Desktop shares `/Users` by default, so a folder in your home folder needs no other setup. The cluster has to be recreated to add the mount, the database's volume is kept, it is in `${KIND_DATA_DIR}/storage`.
2. The `<namespace>-voters-data` PersistentVolume is that node folder, a `hostPath` volume, `ReadOnlyMany`, reserved for the `voters-data` claim, see `voters-data.yaml`. The node folder is the app's `votersDataPath`, default `/var/local-host-data`.
3. The Job mounts the claim at `/data`, read only.

If the folder isn't mounted on the nodes, the Job's pod doesn't start, it stays in `ContainerCreating` with a `hostPath type check failed` event, `kubectl describe pod -n voters -l app=voters-loader`. If the folder is mounted but isn't the data folder, the Job fails, saying so in its log.

The loaders insert a row at a time, and the reference data loaders, the constituency postcodes, names and addresses, load all of the files they're given, whatever `votersPeople` is, so the full data takes hours to load. When the database is empty, `bin/kind-load-data.sh` makes a subset of the data in an `emptyDir`, `/subset`, using `bin/make-data-subset.sh`, and loads that, in a few minutes:

| Data | Subset | Setting |
| --- | --- | --- |
| `parl_constituencies_2025.csv` | All the constituencies | |
| `addresses/addresses-<n>.csv` | The first 5 files, about 5,000 addresses | `votersAddressFiles` |
| `postcodes_with_con.csv` | The postcodes of the subset's addresses and the test people, plus 20 in every constituency | |
| `names/data/*.csv` | One in 200 of the names in `GB.csv`, about 57,000, none from the other countries | `votersNamesSample` |

`votersFullData: "true"` loads all of it instead. A loaded database's Job reads the data folder too, `bin/load-elections.sh` loads the test people and the 2024 general election from it.

`bin/make-data-subset.sh` runs anywhere, e.g. to load a Docker Compose database with a subset:

```bash
./bin/make-data-subset.sh --data-folder ../data --output /tmp/subset
DATA_DIR=/tmp/subset NUM_PEOPLE=1000 ./bin/load-data.sh
```

## Settings

The app's `config` in `apps.yaml` sets these, quote numbers and `true`, e.g. `votersAddressFiles: "10"`, as the loader's are read from the app's ConfigMap, `app-vars-<app>`, which the cluster repository's apps ResourceSet makes:

| Setting | Description | Default |
| --- | --- | --- |
| `votersPeople` | The number of people the loader generates, about three quarters are voters | `1000` |
| `votersAddressFiles` | The number of address files in the data subset | `5` |
| `votersNamesSample` | One in this many of the GB names are in the data subset | `200` |
| `votersFullData` | `"true"` loads all of the data, not a subset, which takes hours | `false` |
| `votersDataPath` | The data folder on the kind nodes, where the kind extra mounts it | `/var/local-host-data` |
| `votersImageTag` | The images' tag, unless the image's own setting is set | `0.0.1` |
| `votersApiImageTag`, `votersDbImageTag`, `votersLoaderImageTag`, `votersElectionManagerImageTag`, `votersSimEngineImageTag`, `votersSimApiImageTag`, `votersMcpImageTag`, `votersChatImageTag` | One image's tag, see Images | `votersImageTag` |
| `chatModel` | The chat's model, e.g. `claude-haiku-5-5` | `claude-sonnet-5-5` |
| `chatEffort` | The chat's effort, `low`, `medium` or `high` | `low` |
| `votersRegistry` | The images' registry | `localhost:5001` |
| `votersDbStorage` | The database volume's size | `2Gi` |

The database's user is `voters`, its password is the app's `voters-db` secret's `PGPASSWORD`, set from the `VOTERS_PGPASSWORD` environment variable, which `deploy-apps.sh` writes to Vault. It is only used when the database's data volume is initialised, so changing the password later needs it changed in the database too.

## Reloading the data

The `voters-loader` Job is kept when it completes, and only loads the data if the `voters` table is empty. To load it again, e.g. with a different `votersPeople`, delete the database's volume so it is initialised again, then delete the Job, Flux recreates both:

```bash
kubectl delete statefulset voters-db -n voters
kubectl delete pvc data-voters-db-0 -n voters
kubectl delete job voters-loader -n voters
flux reconcile kustomization app-voters -n voters
```

## Using it

Add `voters.kubernetes.local.internal` to `/etc/hosts`, see the cluster repository's README, then open `https://voters.kubernetes.local.internal`, or use the CLI:

```bash
./voters-cli/voters-cli.py --url https://voters.kubernetes.local.internal --ca-cert <cluster repository>/resources/CA.cer login admin
./voters-cli/voters-cli.py --url https://voters.kubernetes.local.internal --ca-cert <cluster repository>/resources/CA.cer stats
```

Sign in as `admin` with the `voters-db` secret's `ADMIN_PASSWORD`, if it has one, otherwise with the random password the API logs when it first starts, `kubectl logs -n voters deploy/voters-api | grep 'administrator user'`, as `reader`, which can read everything and change nothing, with the administrator's password, or as `paul.carlton`, a test administrator, with the administrator's password if the secret has one, otherwise `password-<citizen id>`, or as a citizen, with their citizen id and the password `password-<citizen id>`, see [docs/spec/access-control.md](../../docs/spec/access-control.md#test-people). The loader prints the test people's citizen ids, `kubectl logs -n voters job/voters-loader`.

The API is up before the data is loaded. On a new database the `voters-loader` Job adds the test people's users after a few minutes and the citizens' users in its last step, about 20 minutes after it starts with the default settings, so until then only `admin` can sign in and the others get "The username or password is wrong". Wait for the Job to complete:

```bash
kubectl wait --for=condition=complete job/voters-loader -n voters --timeout=60m
```

The API log says where the administrator's password comes from, `kubectl logs -n voters deploy/voters-api | grep 'administrator user'`: if it's the `VOTERS_ADMIN_PASSWORD` environment variable, the password is that variable's value, the `voters-db` secret's `ADMIN_PASSWORD`, set from `VOTERS_ADMIN_PASSWORD` in the shell that ran the cluster repository's `deploy-apps.sh`, not the text `VOTERS_ADMIN_PASSWORD`. To check a user's password without the web UI:

```bash
curl -s --cacert <cluster repository>/resources/CA.cer -H 'Content-Type: application/json' \
  -d '{"username": "paul.carlton", "password": "password-<citizen id>"}' \
  https://voters.kubernetes.local.internal/api/auth/login -o /dev/null -w '%{http_code}\n'
```

200 means the user and password are right, 401 that the user doesn't exist yet or the password is wrong.

A database initialised before access control was added doesn't have its tables. Add them, the test people and the citizens' users, without reloading the data, using `bin/load-users.sh` through a port forward, with the `voters-db` secret's password:

```bash
kubectl port-forward -n voters voters-db-0 15432:5432 &
PGHOST=localhost PGPORT=15432 PGDATABASE=voters PGUSER=voters \
  PGPASSWORD="$(kubectl get secret -n voters voters-db -o jsonpath='{.data.PGPASSWORD}' | base64 -d)" \
  DATA_DIR=../data ./bin/load-users.sh
kill %1
# Restarts the API, so it adds the admin user. Not kubectl rollout restart, Flux undoes its annotation, which rolls
# the API out again, losing the log with admin's password
kubectl delete pod -n voters -l app=voters-api
```

Query the database using `psql` in the database pod:

```bash
kubectl exec -it -n voters voters-db-0 -- psql -U voters -d voters
```

The loader's output is in its pod's log, `kubectl logs -n voters job/voters-loader`.
