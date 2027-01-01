> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# voters-cli

A command line client for the [voters API](../voters-api/README.md), to query and update the voter register. It is a single Python 3 script using only the standard library, so there is nothing to install.

## Connecting to the API

| Option | Environment variable | Default | Description |
| --- | --- | --- | --- |
| `--url` | `VOTERS_API_URL` | `http://localhost:8080` | The API's URL, without `/api` |
| `--ca-cert` | `VOTERS_API_CA_CERT` | | The CA certificate for an `https` URL, e.g. the cluster repository's `resources/CA.cer` |
| `--insecure` | | | Don't verify the `https` certificate |
| `--token` | `VOTERS_API_TOKEN` | The token saved by `login` | The API token, e.g. for a script |
| `-o`, `--output` | | `table` | `table` or `json` |

The options go before the command, e.g. `voters-cli.py -o json get voters 7`.

Where the API runs:

| Environment | URL | CA certificate |
| --- | --- | --- |
| Local, `mvn spring-boot:run` or `./bin/build-run.sh` | `http://localhost:8080` | |
| kind cluster, see [deploy/kind/README.md](../deploy/kind/README.md) | `https://voters.kubernetes.local.internal` | `<aws-eks-voters>/resources/CA.cer` |
| EKS cluster | `https://voters.<ingress domain>` | `<aws-eks-voters>/resources/CA.cer` |

The simplest way to use a cluster's API is `bin/voters-cli.sh`, which sets the URL and the cluster repository's CA certificate for you:

```bash
./bin/voters-cli.sh --kind login paul.carlton   # https://voters.kubernetes.local.internal
./bin/voters-cli.sh --kind stats
./bin/voters-cli.sh --eks login admin           # https://voters.<ingress domain>, read from the EKS cluster
./bin/voters-cli.sh --eks list voters -f q=carlton
./bin/voters-cli.sh --help-cli                  # voters-cli's commands
```

`--eks` reads the EKS cluster's ingress domain using `EKS_KUBECONFIG`, default `~/.kube/eks-voters.yaml`. The CA certificate is `VOTERS_CLUSTER_REPO/resources/CA.cer`, default `../../pc-dae-gitops/aws-eks-voters` from this repository, unless `VOTERS_API_CA_CERT` is set. Without `--kind` or `--eks` it uses `VOTERS_API_URL`, like `voters-cli.py`.

Or set the environment variables once, rather than passing the options to each command, e.g. for the kind cluster:

```bash
export VOTERS_API_URL=https://voters.kubernetes.local.internal
export VOTERS_API_CA_CERT=~/go/src/github.com/pc-dae-gitops/aws-eks-voters/resources/CA.cer
alias voters-cli=$PWD/voters-cli/voters-cli.py
```

The examples below use the `voters-cli` alias, or run `./voters-cli/voters-cli.py` from the repository's root.

## Signing in

The API needs you to sign in. Citizens aged 18 or over sign in with their citizen id, and the password `password-<citizen id>` until they change it, the administrator with `admin`, see [voters-api/README.md](../voters-api/README.md#authentication-and-access).

```bash
voters-cli login admin          # prompts for the password
voters-cli whoami               # who you are, and what you can do with each resource
voters-cli token                # print the saved token, e.g. for voters-mcp, see go/README.md
voters-cli passwd               # change your password, signs out your other sessions
voters-cli logout               # forget the saved token
voters-cli logout --everywhere  # also revoke all your tokens, e.g. the web UI's
```

`login` saves the token in `~/.config/voters-cli/tokens.json`, readable only by you, one per API URL, so you can be signed in to several APIs. It's valid for 8 hours, use `--expires-in-hours`, up to 30 days, for longer. In a script, read the password from stdin, or use a token:

```bash
voters-cli login admin --password-stdin --expires-in-hours 24 < password-file
export VOTERS_API_TOKEN=$(curl -s -X POST $VOTERS_API_URL/api/auth/login -H 'Content-Type: application/json' \
  -d '{"username": "admin", "password": "..."}' | jq -r .token)
```

You only see, and can only change, the records you have access to. A citizen sees their own records, `voters-cli list voters` shows just their own registration.

## Commands

| Command | Does |
| --- | --- |
| `login [username]` | Signs in and saves the token |
| `logout [--everywhere]` | Forgets the saved token, `--everywhere` also revokes all your tokens |
| `whoami` | Shows who you're signed in as and what you can do |
| `token` | Prints the saved token, or `--token`'s, e.g. for voters-mcp's `Authorization` header, see [go/README.md](../go/README.md) |
| `passwd` | Changes your password |
| `access` | Lists the scopes and roles users can be given |
| `grant <user id> <scope> <role> [--constituency id]` | Gives a user a role in a scope, nationally or in a constituency |
| `revoke <user id> <scope> <role> [--constituency id]` | Takes a user's role away |
| `resources` | Lists the resources and their filters |
| `stats` | Shows the number of records you can read in each table, voters on the open register, and living, male and female citizens |
| `list <resource>` | Lists a page of a resource's records |
| `get <resource> <id>` | Shows a record |
| `create <resource>` | Creates a record and shows it, with its id |
| `update <resource> <id>` | Changes some of a record's fields, the others are kept |
| `delete <resource> <id>` | Deletes a record |

`voters-cli --help` and `voters-cli <command> --help` describe the options.

### Resources

The resources are the API's, `/api/<resource>`:

| Resource | Id | Filters |
| --- | --- | --- |
| `voters` | Number | `q`, words in the voter's name, `citizenId`, `postcode`, the start of the postcode, `place`, part of the place's name, `constituency`, part of the constituency's name, `openRegister` |
| `citizens` | Number | `q`, words in the name, `firstName`, `surname`, `gender`, `statusCode`, `alive` |
| `constituencies` | Number | `q`, part of the name or code, `nation`, `region` |
| `postcodes` | Postcode | `q`, the start of the postcode, `constituency`, part of the constituency's name, `conCode` |
| `addresses` | Number | `q`, part of the address, `postcode`, `place`, part of the place's name, `constituency`, part of the constituency's name |
| `places` | Number | `q`, part of the name, `country`, part of the country's name |
| `countries` | Number | `q`, part of the name |
| `births` | Number | `q`, words in the citizen's name, `citizenId`, `parent`, words in either parent's name, `parentId`, either parent, `place`, part of the place's name |
| `marriages` | Number | `q`, words in either partner's name, `citizenId`, either partner, `current`, `true` if not divorced |
| `citizen-changes` | Number | `q`, words in the citizen's name, `citizenId` |
| `first-names` | Number | `q`, part of the name, `gender` |
| `surnames` | Number | `q`, part of the name |
| `citizen-statuses` | Number | |
| `users` | Number | `q`, part of the username, `name`, words in the citizen's name, `citizenId` |

Every resource also has an `id` filter, its records' own ids, and the ids of the other records they refer to, e.g. `addressId`, see [voters-api/README.md](../voters-api/README.md#api-endpoints). Text filters are case insensitive, words in a name match the start or middle of the first name or surname, e.g. `-f q="jo smi"` matches John Smith. Postcodes are stored in upper case without spaces, the API normalises the ones you give, so `sw1a 2aa` matches `SW1A2AA`.

### Listing records

```bash
voters-cli stats
voters-cli list constituencies -f q=bristol
voters-cli list voters -f constituencyId=218 -f openRegister=true --sort registrationDate,desc
voters-cli list citizens -f surname=smith -f alive=true --size 50
voters-cli list postcodes -f q="BB11 2"
voters-cli list marriages -f citizenId=115
voters-cli list voters -f constituency=salisbury --sort address.postcode
voters-cli list addresses -f place=abingdon --sort constituencyName
```

| Option | Description |
| --- | --- |
| `-f`, `--filter KEY=VALUE` | A filter, repeatable, filters are combined with AND |
| `--page N` | The page, from 0 |
| `--size N` | The page size, default 20, maximum 500 |
| `--sort PROPERTY[,asc\|desc]` | The order, a property of the resource's records, default `id` |
| `--all` | Fetch every page, this can be slow for large tables |
| `--columns a,b,c` | The columns the table shows, any of the record's fields |

The table shows a resource's main columns, and the page and number of records on stderr:

```
$ voters-cli list constituencies -f q=bristol --size 3
id   code             name             nation   region      ctype
---  ---------------  ---------------  -------  ----------  -------
379  UKPARL.2025.BSC  Bristol Central  England  South West  borough
380  UKPARL.2025.BSS  Bristol South    England  South West  borough
381  UKPARL.2025.BSE  Bristol East     England  South West  borough

Page 1 of 2, 5 records
```

Use `-o json` for every field, e.g. to process the output with `jq`:

```bash
voters-cli -o json list voters -f postcode=BB11 --all | jq -r '.[].citizenName'
```

### Showing a record

```bash
voters-cli get citizens 115
voters-cli get postcodes "BB11 2JB"
```

```
$ voters-cli get citizens 115
id                 115
statusId           2
statusCode         B
statusDescription  British Citizen
firstNameId        10763
firstName          Vidette
surnameId          6627
surname            Farrales
gender             F
died
birthDate          2008-10-29
voterId            70
```

### Creating and updating records

Fields are set with `--set key=value`, repeatable, or from a JSON file with `--file`, `-` for stdin, `--set` values override the file's. A `key=value` is sent as a string, the API converts it to a number, boolean or date as needed. Use `key:=json` to send a JSON value, e.g. `died:=null` or `details:='{"type": "surname_change"}'`. Dates are `yyyy-mm-dd`.

```bash
# A citizen, the names can be given by name, a name that doesn't exist is added
voters-cli create citizens --set firstName=Ada --set surname=Lovelace --set gender=F --set statusCode=B

# Register them to vote, registrationDate defaults to today and openRegister to false
voters-cli create voters --set citizenId=1215 --set addressId=2405 --set openRegister=true

# Record a marriage, and the change of name
voters-cli create marriages --set partner1Id=1215 --set partner2Id=115 --set marriedDate=2026-06-01
voters-cli update citizens 1215 --set surname=King
voters-cli create citizen-changes --set citizenId=1215 --set changeDate=2026-06-01 \
  --set details:='{"type": "surname_change", "from": "Lovelace", "to": "King"}'

# Take a voter off the open register
voters-cli update voters 70 --set openRegister=false

# A citizen's death, and undoing it
voters-cli update citizens 1215 --set died=2026-12-01
voters-cli update citizens 1215 --set died:=null

# From a file
voters-cli create addresses --file address.json
```

`update` reads the record, changes the fields you give and writes it back, so the other fields are kept. The read-only fields, e.g. `citizenName` or `constituencyName`, are ignored.

The citizen status codes are `A` Active, `B` British Citizen, `N` Naturalized and `F` Foreign National, see `voters-cli list citizen-statuses`.

### Users and their roles

Staff have roles, `READ`, `UPDATE`, `CREATE`, `DELETE`, `ADMIN`, `GRANT` or `REVOKE`, in scopes, `voters`, `registrars`, `locations`, `citizens` or `users`, nationally or per constituency, see [docs/spec/access-control.md](../docs/spec/access-control.md). `grant` and `revoke` need the `GRANT` and `REVOKE` roles in the `users` scope, where you're giving or taking away the role, and you can only grant roles you hold yourself there.

```bash
voters-cli access                                         # the scopes and roles
voters-cli list users -f citizenId=115                    # find a citizen's user, its id is 548
voters-cli grant 548 voters UPDATE --constituency 218     # can change voters in Burnley
voters-cli grant 548 locations READ                       # can read addresses, postcodes and places everywhere
voters-cli revoke 548 voters UPDATE --constituency 218
voters-cli create users --set username=registrar1 --set password=change-me-now \
  --set context:='{"scopes": {"registrars": {"constituencies": [{"id": 218, "role": "ADMIN"}]}}}'
```

Citizens' users are added when the data is loaded, and when they turn 18, and removed when they die.

### Deleting records

```bash
voters-cli delete voters 70
```

A record that other records refer to can't be deleted, e.g. a citizen who is registered to vote, the API returns `409 Conflict`. Delete the records that refer to it first.

## Errors

The CLI prints the API's error and exits with status 1, e.g.:

```
$ voters-cli get citizens 999999999
Error: 404 Not Found: Citizen 999999999 not found
$ voters-cli list voters --sort nope
Error: 400 Bad Request: No property 'nope' found for type 'Voter'
$ voters-cli stats
Error: 401 Unauthorized: Sign in to use the API, see POST /api/auth/login, sign in with: voters-cli --url http://localhost:8080 login
$ voters-cli update voters 70 --set openRegister=false
Error: 403 Forbidden: You don't have access to change voter records
```

`401 Unauthorized` means you aren't signed in, or your token has expired or been revoked, sign in again. `403 Forbidden` means you can read the record but don't have access to change it. A `404 Not Found` can also mean you don't have access to the record.

`Can't reach the API` means the URL is wrong or the API isn't running. A `CERTIFICATE_VERIFY_FAILED` error means `--ca-cert` or `VOTERS_API_CA_CERT` isn't set to the CA that signed the API's certificate.
