> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# Voters on a kind cluster

The manifests in this folder deploy the voters database, API and web UI, the election manager and the simulator to a kind cluster created by the [mac-k8s](https://github.com/pc-dae-gitops/mac-k8s) scripts, with a subset of the data, as the `voters` app in the [aws-eks-voters](https://github.com/pc-dae-gitops/aws-eks-voters) cluster repository's `local-cluster/apps/inputs/apps.yaml`.

| Object | Image | Description |
| --- | --- | --- |
| `voters-db` StatefulSet and Service | `voters-db`, `db/Dockerfile` | PostgreSQL 16, the tables are created from `db/*.sql` when its data volume is first initialised |
| `voters-api` Deployment, Service and Ingress | `voters-api`, `voters-api/Dockerfile` | The API and web UI at `https://voters.<dnsSuffix>`, e.g. `https://voters.kubernetes.local.internal`, from `deploy/api`, which the EKS cluster's `deploy/eks` uses too |
| `voters-loader` Job | `voters-loader`, `db/loader.Dockerfile` | Runs `bin/load-data.sh` with the data subset in the image, if the `voters` table is empty, see `bin/kind-load-data.sh`. If the data is already loaded it brings the schema up to date and loads the elections, `bin/load-elections.sh` |
| `election-manager` StatefulSet | `voters-election-manager`, `go/Dockerfile` | Opens, closes and declares elections, and calls by-elections, from `deploy/election-manager`, see [go/README.md](../../go/README.md) |
| `sim-manager` Deployment and `sim-worker` StatefulSet | `voters-sim-engine`, `go/Dockerfile` | The simulation, from `deploy/sim`. The manager scales the workers to the simulator's worker count, default 2 |
| `sim-api` Deployment and Service | `voters-sim-api`, `simulator/Dockerfile` | The simulator UI and API at `https://voters.<dnsSuffix>/simulator/`, from `deploy/sim`, see [simulator/README.md](../../simulator/README.md) |

## Images

The images are not published, build them and push them to the kind cluster's local registry, `localhost:5001`, before deploying the app, and after changing the code:

```bash
./bin/build-images.sh
```

The image tag is the `voters-api` version in `voters-api/pom.xml`. `--restart` deletes the pods that use the built images, so they start with them; not `kubectl rollout restart`, which Flux undoes. `--images` builds some of them, e.g. `--images voters-sim-engine --restart`.

A new tag recreates the `voters-loader` Job, which brings a loaded database's schema up to date. A StatefulSet's pod stuck pulling an image that wasn't pushed yet isn't replaced when the tag changes: delete it, e.g. `kubectl delete pod -n voters election-manager-0`.

The loaders insert a row at a time, so the full data takes hours to load. The `voters-loader` image has a subset of the data in `../data`, the folder `bin/setup-aws.sh` uploads to the manager VM, use `--data-folder` to use another folder:

| Data | Subset | Option |
| --- | --- | --- |
| `parl_constituencies_2025.csv` | All the constituencies | |
| `addresses/addresses-<n>.csv` | The first 5 files, about 5,000 addresses | `--address-files` |
| `postcodes_with_con.csv` | The postcodes of the subset's addresses, about 4,800, in about 56 constituencies | |
| `names/data/*.csv` | One in 200 of the names in `GB.csv`, about 57,000, none from the other countries | `--names-sample` |

## Settings

The app's `config` in `apps.yaml` sets:

| Setting | Description | Default |
| --- | --- | --- |
| `votersPeople` | The number of people the loader generates, about three quarters are voters | `1000` |
| `votersImageTag` | The images' tag | `0.0.1` |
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

Sign in as `admin` with the `voters-db` secret's `ADMIN_PASSWORD`, if it has one, otherwise with the random password the API logs when it first starts, `kubectl logs -n voters deploy/voters-api | grep 'administrator user'`, or as `paul.carlton`, a test administrator, or a citizen, with their citizen id, both with the password `password-<citizen id>`, see [docs/spec/access-control.md](../../docs/spec/access-control.md#test-people). The loader prints the test people's citizen ids, `kubectl logs -n voters job/voters-loader`.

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
