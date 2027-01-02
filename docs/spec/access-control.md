> **Confidentiality:** Internal
> **Document Status:** DRAFT - REVIEWED BY AI

# Access control implementation

How the voters API implements [design.md](design.md): users, roles and scopes, sign in with tokens, and an aspect that limits each user to the records and operations they have access to.

## Summary

- Every request to `/api/**` needs a bearer token, from `POST /api/auth/login`, except signing in. The web UI shows a sign in screen and `voters-cli login` saves a token.
- Every living citizen aged 18 or over is a user, with the username `<citizen id>` and the password `password-<citizen id>`. They can read their own records and their children's under 18.
- Administrators, and citizens given roles, have roles in **scopes**: `voters`, `registrars`, `locations`, `citizens` and `users`, nationally or per constituency.
- The read-only user, `reader`, has `READ` nationally in every scope. It and the real people, the test people, have the administrator's password, see [Passwords](#passwords).
- Only users with `READ` in the `chat` scope may use the chat service.
- `security.AccessControlAspect` applies each user's access to the services' operations. Lists only return the records the user can read, and changes outside their access are rejected and rolled back.

## Tables

| Table | File | Contents |
| --- | --- | --- |
| `roles` | `db/roles.sql` | `id`, `name`, `permissions`, the operations the role allows, `description` |
| `scopes` | `db/scopes.sql` | `name`, `description`, `constituency_scoped`, `default_role_id`, `resources`, the resources the scope covers and the operations allowed on each |
| `users` | `db/users.sql` | `username`, `citizen_id`, `password`, a bcrypt hash, `context`, the user's roles, `token_version`, `real_person`, set for the test people's users, see [Passwords](#passwords), and the `sync_citizen_users` function |
| `auth_keys` | `db/auth-keys.sql` | The key tokens are signed with |

The design's "groups" are the scopes. The `scopes` table defines what each scope can do, so a scope can be added, or changed, without changing the API. For example, to let a new `electoral-officers` scope read voters and addresses per constituency:

```sql
INSERT INTO scopes (name, description, constituency_scoped, resources) VALUES
('electoral-officers', 'Read the register', TRUE, '{"voters": ["READ"], "addresses": ["READ"]}');
```

The API caches the roles, scopes and constituencies for a minute.

### Roles

| Id | Role | Permissions |
| --- | --- | --- |
| 1 | `READ` | `READ` |
| 2 | `UPDATE` | `READ`, `UPDATE` |
| 3 | `CREATE` | `READ`, `CREATE` |
| 4 | `DELETE` | `READ`, `DELETE` |
| 5 | `ADMIN` | `READ`, `CREATE`, `UPDATE`, `DELETE` |
| 6 | `GRANT` | `READ`, `GRANT` |
| 7 | `REVOKE` | `READ`, `REVOKE` |

`UPDATE`, `CREATE` and `DELETE` include `READ`, as changing a record needs reading it. `GRANT` and `REVOKE` only apply to the `users` scope.

### Scopes

| Scope | Per constituency | Resources |
| --- | --- | --- |
| `voters` | Yes | `voters`, `addresses`, all operations, `citizens`, read |
| `registrars` | Yes | `births`, `marriages`, all operations, `deaths`, update, `citizens`, read |
| `locations` | Yes | `addresses`, `postcodes`, `places`, `constituencies`, `countries`, all operations |
| `citizens` | National only | `citizens`, `citizen-changes`, `citizen-statuses`, `first-names`, `surnames`, all operations, `deaths`, update |
| `users` | Yes | `users`, all operations, `GRANT` and `REVOKE` |
| `reference` | National only | `constituencies`, `countries`, `places`, `first-names`, `surnames`, `citizen-statuses`, and `parties`, `elections`, `contests`, `candidates`, `vacancies` and `parliament`, read. Its default role, `READ`, is given to every signed in user |
| `elections` | Yes | `elections`, `parties`, `candidates`, all operations, `contests`, `vacancies`, read. Elections and parties are in no constituency, so only national roles manage them; a constituency's roles manage its contests' candidates |
| `simulator` | National only | `simulator`, read and update: the simulator's clock, workers, rates, forecasts and exclusions, checked by `sim-api`, see [simulator/README.md](../../simulator/README.md) |
| `chat` | National only | `chat`, read: using the chat service. No default role. The reader and the administrator have it, and the real people whose entry in `test-people.json` says `"chat": true`, see [Test people](#test-people). `AccessControl.canChat` checks it, and `GET /api/auth/me`'s `permissions` has `"chat": ["READ"]` for users who have it |

Voting needs no role: a citizen who can vote in a contest votes as themselves, `POST /api/ballot`, see [elections.md](elections.md) section 7.3. `deaths` is recording a citizen's death, `PUT /api/citizens/{id}/deceased`. A user's role only allows an operation on a resource if the scope allows it too, e.g. `ADMIN` in `voters` only lets them read citizens.

## Users' contexts

The design's example isn't valid JSON, the API uses this form:

```json
{"scopes": {
    "voters": {"national": "READ", "constituencies": [{"id": 218, "role": "ADMIN"}, {"id": 12, "role": ["UPDATE", "CREATE"]}]},
    "users": {"national": ["GRANT", "REVOKE"]}
}}
```

- A role is a role's id or name, or a list of them.
- `national` applies to every constituency not in `constituencies`. A constituency's entry overrides it for that constituency, e.g. `"national": "ADMIN"` with `{"id": 12, "role": "READ"}` can change records everywhere except constituency 12. Both are optional.
- The `scopes`, and a scope's value, can also be a list of objects, which are merged, as in the design's example.
- A context is checked when it's saved: unknown scopes, roles, fields or constituencies, and constituency roles in a national only scope, are rejected with `400 Bad Request`.
- Citizens' contexts are empty, `{}`.

## Which records are in a constituency

Citizens have no address, so a citizen's **domicile** is their voter registration's address, or, if they aren't registered, e.g. children, their parents' voter registrations' addresses. An address's constituency is its `constituency_id`, or, as the loaders leave that unset, its postcode's constituency.

| Resource | In the constituencies of |
| --- | --- |
| `voters` | Its address |
| `addresses` | Itself |
| `postcodes` | Its `con_code` |
| `places` | Its addresses |
| `constituencies` | Itself |
| `citizens`, `deaths`, `citizen-changes` | The citizen's domicile |
| `births` | The citizen's, father's and mother's domiciles |
| `marriages` | Both partners' domiciles |
| `users` | Its citizen's domicile, none for administrators who aren't citizens |
| `countries`, `first-names`, `surnames`, `citizen-statuses` | None |

A record in several constituencies is accessible if any of them is. Records in no constituency, e.g. countries, or addresses whose postcode has no constituency, are only accessible with a national role.

## Citizens' own records

A citizen can read their own, and their children under 18's, citizen record, birth record, marriages, voter registration and its address, and their own user. They can't read record changes, the design doesn't list them. They can read the reference data. A citizen given roles has both.

## Enforcement

`security.AccessControl` works out a user's access to a resource for an operation, the union of their access in each scope that covers it:

- national access, to every constituency except some, and to records in no constituency
- or access to a list of constituencies
- and, for citizens reading, their own records

Each service's `accessPolicy()` says how its records relate to constituencies and citizens, as JPA specifications, see `service.Domicile`. `security.AccessControlAspect`, a Spring AOP aspect, applies the access to every `CrudService` operation:

| Operation | Without access |
| --- | --- |
| List | Only the accessible records are returned, the restriction is part of the query, so paging and counts are right |
| Get | `404 Not Found` |
| Create | `403 Forbidden`, if the new record is outside the user's access its insert is rolled back |
| Update | `404 Not Found` if they can't read it, `403 Forbidden` if they can't change it, or if the changed record would be outside their access, e.g. moving a voter to another constituency, which is rolled back |
| Delete | `404 Not Found` if they can't read it, `403 Forbidden` if they can't delete it |

Other service methods are annotated with `@AccessChecked`, e.g. `CitizenService.markAsDeceased` is an update of `deaths`. `/api/statistics` counts only the records the user can read, and leaves out resources they can't read. The aggregate statistics, `/api/statistics/citizens`, `voters` and `changes`, apply the same access in SQL, see [aggregates.md](aggregates.md).

### Granting and revoking

Giving a user roles needs the `GRANT` role in the `users` scope, and taking them away `REVOKE`, nationally for national roles, or in the constituency for a constituency's roles. Users can only grant roles they hold themselves, in the same scope, nationally, or in the constituency, where their national roles apply unless they have roles for that constituency. A role is held if the user's roles there allow all its operations, e.g. holding `ADMIN` lets them grant `UPDATE`. A user can only see, and so change, the users domiciled where they have access. `PUT /api/users/{id}/context` changes only a user's roles, so it needs `GRANT` or `REVOKE`, `PUT /api/users/{id}` needs `UPDATE` too.

## Tokens

- `POST /api/auth/login` checks the username and password and returns a JWT, signed with HMAC SHA-256, valid for 8 hours by default, or `expiresInHours`, up to 30 days.
- Requests send it as `Authorization: Bearer <token>`. The user is read from the database on each request, so changes to their roles apply at once, and their token stops working if they're removed, e.g. when a citizen dies.
- Changing a password, or `POST /api/auth/logout`, increments the user's `token_version`, which revokes all their tokens.
- The signing key is `VOTERS_JWT_SECRET`, or the `auth_keys` table's newest key, added when the API first starts, so every replica uses the same key and tokens survive restarts. Adding a key to `auth_keys` revokes every token.

## Passwords

- Passwords are bcrypt hashes. `sync_citizen_users` hashes citizens' initial passwords with cost 4, so loading large populations is quick, and the API rehashes a password with cost 10 when its user signs in.
- The `admin` user is added when the API starts, if it doesn't exist, and given every role nationally in every scope on every start, so it has new scopes and roles too. Its password is `VOTERS_ADMIN_PASSWORD`, which always wins: the API resets the administrator's password to it on every start if it differs, revoking its tokens, and refuses to change it through the API. If it isn't set, the administrator is added with a random password, which is logged once, and can be changed.
- The read-only user, `reader`, `VOTERS_READER_USERNAME`, is added when the API starts too, with the administrator's password, and given `READ` nationally in every scope, the `chat` scope's included, on every run, so it has new scopes too, and no other role.
- The real people are the users `load-test-people.py` adds for the test people, which it marks with `users.real_person`. The API doesn't map the column, so it still starts on a database `bin/upgrade-db.sh` hasn't added it to, and logs a warning.
- When `VOTERS_ADMIN_PASSWORD` is set, the reader's and the real people's passwords are the administrator's: every `VOTERS_BOOTSTRAP_RETRY`, default a minute, the API copies the administrator's password hash to them if theirs differs, revoking their tokens, and refuses to change their passwords through the API. A real person added by the loader has `password-<citizen id>` until then. When it isn't set, their passwords are left as they are.
- Sharing the administrator's password means anyone who knows the reader's, or a real person's, password knows the administrator's. That was accepted for convenience, see issue #74. `VOTERS_ADMIN_PASSWORD`, the `voters-db` secret's `ADMIN_PASSWORD` on a cluster, is the one place to change all of them.

## Keeping users in step with citizens

`sync_citizen_users` adds users for living citizens aged 18 or over and removes the users of citizens who have died, or are under 18. It runs:

- in `bin/load-data.sh` and `bin/load-users.sh`, as `db/load-users.py`
- when a citizen or birth record is created or changed, for that citizen
- daily at 02:30, for citizens who have turned 18

Citizens without a birth record aren't added, as their age is unknown. Deleting a living adult citizen's user only lasts until the next sync.

## Test people

`db/load-test-people.py` adds the known people in the data folder's `test-people.json` to every load, run by `bin/load-data.sh` and `bin/load-users.sh`, with their addresses, birth records, marriage, voter registrations and users. It keeps people who already exist, found by their name and date of birth, and corrects their birth records and marriages to the file's details, so it can be run again, e.g. after editing the file.

| Person | Username | Born | Address | Roles |
| --- | --- | --- | --- | --- |
| Paul Carlton | `paul.carlton` | 13 May 1961, Gillingham, Kent | 11 Wyndham Road, Salisbury, SP1 3AA | Every role nationally in every scope, `chat` only if his entry says `"chat": true` |
| Paula Carlton, née Ryan | `paula.carlton` | 17 July 1963, Salisbury | 11 Wyndham Road, Salisbury, SP1 3AA | Citizen |
| Olivia Carlton, Paul and Paula's daughter | `olivia.carlton` | 11 November 1994, Salisbury | 30 Kempster Close, Abingdon, OX14 3UU | Citizen |

Their users are marked as real people's, so their password is the administrator's when `VOTERS_ADMIN_PASSWORD` is set, see [Passwords](#passwords), otherwise `password-<citizen id>`, which the loader prints, until they change it. A person's entry may say `"admin": true`, for every role nationally in every scope but `chat`, and `"chat": true`, for `READ` in the `chat` scope, default false, which the loader takes away again when the entry no longer says so. The chat service runs on a personal Claude subscription, which mustn't be shared with other people, so only give `chat` to the subscription's owner. `python3 db/load-test-people.py --help` lists the fields. Paul and Paula married on 23 August 1992, when Paula changed her surname from Ryan, recorded as a citizen change, as `load-synthetic-people.py` records them. The places table's Gillingham is both the Kent and Dorset towns, so Paul's birth place is a separate place, Gillingham, Kent. Their voter registrations are from their 18th birthdays.

## Known limitations

- The initial passwords, `password-<citizen id>`, are predictable, as the design asks. Real use needs citizens to change them, or a different way of issuing them.
- There's no limit on sign in attempts.
- The reader and the real people share the administrator's password when `VOTERS_ADMIN_PASSWORD` is set.
- The access restrictions are subqueries on voters, births and addresses. They were tested on the kind cluster's data subset, about 1,200 citizens, and haven't been measured on a full population.
- Tokens are kept in the browser's `localStorage`, so a script injected into the web UI could read them.
