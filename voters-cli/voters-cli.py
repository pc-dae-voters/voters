#!/usr/bin/env python3
"""Command line client for the voters API, see README.md.

Uses only the Python standard library. The API's URL is --url or VOTERS_API_URL, default http://localhost:8080. Sign in
with the login command, which saves the API's token in ~/.config/voters-cli/tokens.json, or set VOTERS_API_TOKEN.
"""

import argparse
import getpass
import json
import os
import shutil
import ssl
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http import HTTPStatus

# The API's resources, /api/<resource>, with the columns the table output shows by default
RESOURCES = {
    "voters": ["id", "citizenName", "address", "postcode", "constituencyName", "openRegister", "registrationDate"],
    "citizens": ["id", "firstName", "surname", "gender", "statusCode", "birthDate", "died", "voterId"],
    "constituencies": ["id", "code", "name", "nation", "region", "ctype"],
    "postcodes": ["postcode", "conCode", "constituencyName"],
    "addresses": ["id", "address", "postcode", "placeName", "constituencyName"],
    "places": ["id", "name", "countryName"],
    "countries": ["id", "name"],
    "births": ["id", "citizenId", "citizenName", "date", "placeName", "fatherName", "motherName"],
    "marriages": ["id", "partner1Id", "partner1Name", "partner2Id", "partner2Name", "marriedDate", "divorcedDate"],
    "citizen-changes": ["id", "citizenId", "citizenName", "changeDate", "details"],
    "first-names": ["id", "name", "gender"],
    "surnames": ["id", "name"],
    "citizen-statuses": ["id", "code", "description"],
    "users": ["id", "username", "citizenId", "citizenName", "context"],
    "parties": ["code", "name", "colour", "abstains"],
    "elections": ["id", "name", "electionDate", "type", "status", "constituency", "contests"],
    "contests": ["id", "election", "electionDate", "status", "constituency", "electorate", "votesCast", "majority"],
    "candidates": ["id", "election", "constituency", "partyCode", "name", "votes", "share", "elected"],
    "vacancies": ["id", "constituency", "member", "partyCode", "vacatedOn", "reason", "byElectionDate", "filledOn"],
}

FILTERS = {
    "voters": "q (name), citizenId, postcode, place, constituency, openRegister",
    "citizens": "q (name), firstName, surname, gender, statusCode, alive",
    "constituencies": "q (name or code), nation, region",
    "postcodes": "q (postcode prefix), conCode, constituency",
    "addresses": "q (address), postcode, place, constituency",
    "places": "q (name), country",
    "countries": "q (name)",
    "births": "q (name), citizenId, parent (name), parentId, place",
    "marriages": "q (either partner's name), citizenId (either partner), current",
    "citizen-changes": "q (citizen's name), citizenId",
    "first-names": "q (name), gender",
    "surnames": "q (name)",
    "citizen-statuses": "",
    "users": "q (username), name (citizen's name), citizenId",
    "parties": "q (name or code)",
    "elections": "q (name), type, status, from, to, constituencyId",
    "contests": "electionId, constituencyId, constituency, status",
    "candidates": "contestId, electionId, constituencyId, citizenId, partyCode",
    "vacancies": "constituencyId, open, reason",
}

TOKENS_FILE = os.path.join(os.environ.get("XDG_CONFIG_HOME") or os.path.expanduser("~/.config"), "voters-cli",
                           "tokens.json")

# Fields set by id or by name, see cmd_update
NAMED_IDS = {"firstNameId": "firstName", "surnameId": "surname", "statusId": "statusCode"}


class ApiError(Exception):
    pass


def load_tokens():
    try:
        with open(TOKENS_FILE, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return {}


def save_tokens(tokens):
    """Saves the tokens, by API URL, readable only by the user."""
    os.makedirs(os.path.dirname(TOKENS_FILE), mode=0o700, exist_ok=True)
    fd = os.open(TOKENS_FILE, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(tokens, f, indent=2)


class Client:
    def __init__(self, url, ca_cert=None, insecure=False, token=None):
        self.url = url.rstrip("/")
        self.base = self.url + "/api/"
        self.token = token or load_tokens().get(self.url)
        self.context = None
        if insecure:
            self.context = ssl._create_unverified_context()
        elif ca_cert:
            self.context = ssl.create_default_context(cafile=ca_cert)

    def request(self, method, path, params=None, body=None):
        url = self.base + path
        if params:
            url += "?" + urllib.parse.urlencode({k: v for k, v in params.items() if v is not None})
        data = json.dumps(body).encode() if body is not None else None
        # Each call sends a new request id, which the API returns and logs, see the README's Request, correlation and
        # trace IDs
        request_id = str(uuid.uuid4())
        req = urllib.request.Request(url, data=data, method=method,
                                     headers={"Accept": "application/json", "X-Request-ID": request_id})
        if self.token:
            req.add_header("Authorization", f"Bearer {self.token}")
        if data is not None:
            req.add_header("Content-Type", "application/json")
        try:
            with urllib.request.urlopen(req, context=self.context) as res:
                content = res.read()
                return json.loads(content) if content else None
        except urllib.error.HTTPError as e:
            request_id = (e.headers.get("X-Request-ID") if e.headers else None) or request_id
            try:
                problem = json.loads(e.read())
                detail = problem.get("detail") or problem.get("error") or problem
                if isinstance(problem, dict):
                    request_id = problem.get("requestId") or request_id
            except ValueError:
                detail = e.reason or HTTPStatus(e.code).phrase
            if e.code >= 500 and request_id:
                # Quote it to find the request's log lines and trace
                detail = f"{detail} (request id {request_id})"
            if e.code == 401 and path != "auth/login":
                detail = f"{detail}, sign in with: voters-cli --url {self.url} login"
            reason = e.reason or HTTPStatus(e.code).phrase
            raise ApiError(f"{e.code} {reason}: {detail}") from None
        except urllib.error.URLError as e:
            raise ApiError(f"Can't reach the API at {self.base}: {e.reason}") from None


def parse_assignments(items):
    """key=value sets a string, the API converts it to a number, boolean or date as needed. key:=json sets a JSON
    value, e.g. details:='{"type": "surname_change"}' or died:=null."""
    values = {}
    for item in items or []:
        key, sep, value = item.partition("=")
        if not sep or not key:
            raise ApiError(f"Expected key=value or key:=json, not {item}")
        if key.endswith(":"):
            try:
                values[key[:-1]] = json.loads(value)
            except ValueError:
                raise ApiError(f"{key}= must be followed by JSON, not {value}") from None
        else:
            values[key] = value
    return values


def read_body(args):
    body = {}
    if args.file:
        source = sys.stdin if args.file == "-" else open(args.file, encoding="utf-8")
        with source:
            body = json.load(source)
    body.update(parse_assignments(args.set))
    return body


def format_value(value):
    if value is None:
        return ""
    if isinstance(value, bool):
        return "yes" if value else "no"
    if isinstance(value, (dict, list)):
        return json.dumps(value, separators=(",", ":"))
    return str(value)


def print_table(rows, columns):
    if not rows:
        print("No records found.")
        return
    columns = columns or list(rows[0].keys())
    cells = [[format_value(row.get(c)) for c in columns] for row in rows]
    widths = [max(len(c), *(len(r[i]) for r in cells)) for i, c in enumerate(columns)]
    # Shrink the widest columns until the table fits the terminal
    available = shutil.get_terminal_size((160, 24)).columns - 2 * (len(columns) - 1)
    while sum(widths) > available and max(widths) > 12:
        widths[widths.index(max(widths))] -= 1
    clip = lambda text, w: text if len(text) <= w else text[: max(w - 1, 0)] + "…"
    print("  ".join(clip(c, w).ljust(w) for c, w in zip(columns, widths)).rstrip())
    print("  ".join("-" * w for w in widths))
    for r in cells:
        print("  ".join(clip(v, w).ljust(w) for v, w in zip(r, widths)).rstrip())


def print_record(record):
    width = max(len(k) for k in record)
    for key, value in record.items():
        print(f"{key.ljust(width)}  {format_value(value)}")


def output(args, data, columns=None):
    if args.output == "json":
        json.dump(data, sys.stdout, indent=2)
        print()
    elif isinstance(data, list):
        print_table(data, columns)
    elif data is not None:
        print_record(data)


def resource_arg(value):
    if value not in RESOURCES:
        raise argparse.ArgumentTypeError(f"unknown resource {value}, one of: {', '.join(RESOURCES)}")
    return value


def cmd_resources(client, args):
    # Every resource also has an id filter, and the ids of the records they refer to, e.g. citizenId, see the API's
    # README.md
    rows = [{"resource": name, "filters": ", ".join(f for f in ("id", FILTERS[name]) if f)} for name in RESOURCES]
    output(args, rows, ["resource", "filters"])


def cmd_stats(client, args):
    stats = client.request("GET", "statistics")
    if args.output == "json":
        output(args, stats)
        return
    rows = [{"table": k, "rows": v} for k, v in stats["counts"].items()]
    rows += [{"table": k, "rows": stats[k]} for k in ("votersOnOpenRegister", "citizensAlive", "citizensMale", "citizensFemale")]
    print_table(rows, ["table", "rows"])


def cmd_list(client, args):
    params = parse_assignments(args.filter)
    params.update({"page": args.page, "size": args.size, "sort": args.sort})
    rows = []
    while True:
        page = client.request("GET", args.resource, params)
        rows += page["content"]
        info = page["page"]
        if not args.all or info["number"] + 1 >= info["totalPages"]:
            break
        params["page"] = info["number"] + 1
    columns = args.columns.split(",") if args.columns else RESOURCES[args.resource]
    output(args, rows, columns)
    if args.output == "table" and not args.all:
        print(f"\nPage {info['number'] + 1} of {max(info['totalPages'], 1)}, {info['totalElements']} records", file=sys.stderr)


def cmd_parliament(client, args):
    params = {"date": args.date, "compareTo": args.compare_to}
    data = client.request("GET", "parliament", params)
    if args.output == "json":
        output(args, data)
        return
    status = "hung parliament, largest party" if data["hung"] else "majority"
    print(f"Parliament on {data['asOf']}: {data['government']} {status}, working majority {data['workingMajority']}, "
          f"{data['vacant']} vacant, {data['majorityNeeded']} needed for a majority")
    if data.get("compareToName"):
        print(f"Change since {data['compareToName']}")
    print_table(data["parties"], ["code", "name", "seats", "change", "abstains"])
    if args.members:
        print()
        print_table(data["members"], ["constituency", "name", "partyCode", "electedOn", "byElection"])
    if data["vacancies"]:
        print()
        print_table(data["vacancies"], ["constituency", "partyCode", "vacatedOn", "reason", "byElectionDate"])


def cmd_clock(client, args):
    output(args, client.request("GET", "clock"))


def cmd_ballot(client, args):
    ballot = client.request("GET", "ballot")
    if args.output == "json":
        output(args, ballot)
        return
    state = "open" if ballot["open"] else "not open"
    print(f"{ballot['election']} in {ballot['constituency']} on {ballot['electionDate']}, polls {ballot['pollsOpen']} "
          f"to {ballot['pollsClose']}, {state}, {'you have voted' if ballot['voted'] else 'you have not voted'}")
    print_table(ballot["candidates"], ["id", "partyCode", "name"])


def cmd_vote(client, args):
    ballot = client.request("GET", "ballot")
    candidates = {str(c["id"]): c for c in ballot["candidates"]}
    candidates.update({c["partyCode"].lower(): c for c in ballot["candidates"] if c["partyCode"] != "IND"})
    choice = candidates.get("invalid" if args.spoil else str(args.candidate).lower())
    if choice is None:
        sys.exit(f"{args.candidate} isn't standing, see voters-cli ballot")
    client.request("POST", "ballot", body={"contestId": ballot["contestId"], "candidateId": choice["id"]})
    print(f"Voted in {ballot['election']}" + (", your ballot is spoilt" if args.spoil else ""))


def cmd_get(client, args):
    output(args, client.request("GET", f"{args.resource}/{urllib.parse.quote(args.id)}"))


def cmd_create(client, args):
    output(args, client.request("POST", args.resource, body=read_body(args)))


def cmd_update(client, args):
    path = f"{args.resource}/{urllib.parse.quote(args.id)}"
    record = client.request("GET", path)
    changes = read_body(args)
    # The API uses a name or status code in preference to its id, see CitizenDto, so a changed id clears the
    # record's current name or code
    for id_key, name_key in NAMED_IDS.items():
        if id_key in changes and name_key in record and name_key not in changes:
            changes[name_key] = None
    record.update(changes)
    output(args, client.request("PUT", path, body=record))


def cmd_login(client, args):
    username = args.username or input("Username: ")
    password = sys.stdin.readline().rstrip("\n") if args.password_stdin else getpass.getpass("Password: ")
    body = {"username": username, "password": password, "expiresInHours": args.expires_in_hours}
    result = client.request("POST", "auth/login", body={k: v for k, v in body.items() if v is not None})
    tokens = load_tokens()
    tokens[client.url] = result["token"]
    save_tokens(tokens)
    user = result["user"]
    print(f"Signed in to {client.url} as {user['name']} ({user['username']}), until {result['expiresAt']}",
          file=sys.stderr)


def cmd_logout(client, args):
    if args.everywhere:
        client.request("POST", "auth/logout")
    tokens = load_tokens()
    tokens.pop(client.url, None)
    save_tokens(tokens)
    print(f"Signed out of {client.url}{' everywhere' if args.everywhere else ''}", file=sys.stderr)


def cmd_token(client, args):
    """Prints the token, e.g. for voters-mcp's Authorization header, see go/README.md."""
    if not client.token:
        raise ApiError(f"Not signed in to {client.url}, run: voters-cli login")
    print(client.token)


def cmd_whoami(client, args):
    me = client.request("GET", "auth/me")
    if args.output == "json":
        output(args, me)
        return
    print_record({"username": me["username"], "name": me["name"], "citizenId": me["citizenId"]})
    print()
    rows = [{"resource": r, "operations": ", ".join(ops)} for r, ops in me["permissions"].items()]
    print_table(rows, ["resource", "operations"])


def cmd_passwd(client, args):
    current = getpass.getpass("Current password: ")
    new = getpass.getpass("New password: ")
    if new != getpass.getpass("New password again: "):
        raise ApiError("The new passwords don't match")
    result = client.request("POST", "auth/password", body={"currentPassword": current, "newPassword": new})
    tokens = load_tokens()
    tokens[client.url] = result["token"]
    save_tokens(tokens)
    print("Changed your password, your other sessions are signed out", file=sys.stderr)


def cmd_access(client, args):
    scopes = client.request("GET", "access/scopes")
    roles = client.request("GET", "access/roles")
    if args.output == "json":
        output(args, {"scopes": scopes, "roles": roles})
        return
    print_table([{"scope": s["name"], "constituencies": "yes" if s["constituencyScoped"] else "national only",
                  "resources": "; ".join(f"{r} {','.join(ops)}" for r, ops in s["resources"].items())}
                 for s in scopes], ["scope", "constituencies", "resources"])
    print()
    print_table([{"id": r["id"], "role": r["name"], "permissions": ", ".join(r["permissions"])} for r in roles],
                ["id", "role", "permissions"])


def role_names(client):
    return {r["id"]: r["name"] for r in client.request("GET", "access/roles")}


def normalise_roles(value, names):
    """A context's role value, an id, name or list of them, as a set of names."""
    values = value if isinstance(value, list) else [] if value is None else [value]
    return {names.get(v, str(v)) if isinstance(v, int) else str(v).upper() for v in values}


def cmd_grant(client, args, revoke=False):
    names = role_names(client)
    role = args.role.upper()
    if role not in names.values():
        raise ApiError(f"Unknown role {args.role}, one of: {', '.join(names.values())}")
    user = client.request("GET", f"users/{args.user}")
    scopes = (user.get("context") or {}).get("scopes") or {}
    if isinstance(scopes, list):
        scopes = {k: v for item in scopes for k, v in item.items()}
    scope = scopes.get(args.scope) or {}
    if args.constituency is None:
        roles = normalise_roles(scope.get("national"), names)
        roles = roles - {role} if revoke else roles | {role}
        scope = {k: v for k, v in scope.items() if k != "national"}
        if roles:
            scope["national"] = sorted(roles)
    else:
        entries, found = [], False
        for entry in scope.get("constituencies") or []:
            roles = normalise_roles(entry.get("role"), names)
            if entry.get("id") == args.constituency:
                found = True
                roles = roles - {role} if revoke else roles | {role}
            if roles:
                entries.append({"id": entry.get("id"), "role": sorted(roles)})
        if not found and not revoke:
            entries.append({"id": args.constituency, "role": [role]})
        scope = {k: v for k, v in scope.items() if k != "constituencies"}
        if entries:
            scope["constituencies"] = entries
    if scope:
        scopes[args.scope] = scope
    else:
        scopes.pop(args.scope, None)
    updated = client.request("PUT", f"users/{args.user}/context", body={"scopes": scopes} if scopes else {})
    output(args, updated["context"] if args.output == "json" else
           {"user": updated["username"], "context": updated["context"]})


def cmd_delete(client, args):
    client.request("DELETE", f"{args.resource}/{urllib.parse.quote(args.id)}")
    print(f"Deleted {args.resource} {args.id}", file=sys.stderr)


def build_parser():
    parser = argparse.ArgumentParser(
        prog="voters-cli",
        description="Query and update the voter register using the voters API.",
        epilog="Examples:\n"
               "  voters-cli login admin\n"
               "  voters-cli list constituencies -f q=bristol\n"
               "  voters-cli list voters -f constituencyId=12 --sort registrationDate,desc\n"
               "  voters-cli get citizens 42\n"
               "  voters-cli create citizens --set firstName=Ada --set surname=Lovelace --set gender=F --set statusCode=B\n"
               "  voters-cli update voters 7 --set openRegister=true\n"
               "  voters-cli delete marriages 3\n"
               "  voters-cli grant 548 voters UPDATE --constituency 218",
        formatter_class=argparse.RawDescriptionHelpFormatter,
    )
    parser.add_argument("--url", default=os.environ.get("VOTERS_API_URL", "http://localhost:8080"),
                        help="the API's URL, default VOTERS_API_URL or http://localhost:8080")
    parser.add_argument("--ca-cert", default=os.environ.get("VOTERS_API_CA_CERT"),
                        help="CA certificate for an https URL, e.g. the cluster repository's resources/CA.cer, default VOTERS_API_CA_CERT")
    parser.add_argument("--insecure", action="store_true", help="don't verify the https certificate")
    parser.add_argument("--token", default=os.environ.get("VOTERS_API_TOKEN"),
                        help="the API token, default VOTERS_API_TOKEN or the token saved by login")
    parser.add_argument("-o", "--output", choices=["table", "json"], default="table", help="output format, default table")
    sub = parser.add_subparsers(dest="command", required=True, metavar="command")

    p = sub.add_parser("login", help="sign in and save the API's token")
    p.add_argument("username", nargs="?", help="your username, a citizen's id for citizens, prompted for if not given")
    p.add_argument("--password-stdin", action="store_true", help="read the password from stdin, e.g. in scripts")
    p.add_argument("--expires-in-hours", type=int, help="how long the token is valid for, up to the API's maximum")
    p.set_defaults(func=cmd_login)

    p = sub.add_parser("logout", help="forget the saved token")
    p.add_argument("--everywhere", action="store_true", help="also revoke all your tokens, signing you out everywhere")
    p.set_defaults(func=cmd_logout)

    sub.add_parser("whoami", help="show who you are signed in as and what you can do").set_defaults(func=cmd_whoami)
    sub.add_parser("token", help="print the saved token, e.g. for voters-mcp's Authorization header").set_defaults(func=cmd_token)
    sub.add_parser("passwd", help="change your password").set_defaults(func=cmd_passwd)
    sub.add_parser("access", help="list the scopes and roles users can be given").set_defaults(func=cmd_access)

    for name, revoke in (("grant", False), ("revoke", True)):
        p = sub.add_parser(name, help=f"{name} a user a role in a scope, nationally or in a constituency"
                           if not revoke else "revoke a user's role in a scope, nationally or in a constituency")
        p.add_argument("user", help="the user's id, see voters-cli list users")
        p.add_argument("scope", help="the scope, see voters-cli access")
        p.add_argument("role", help="the role, e.g. READ or ADMIN, see voters-cli access")
        p.add_argument("--constituency", type=int, help="the constituency's id, the national role if not given")
        p.set_defaults(func=lambda c, a, revoke=revoke: cmd_grant(c, a, revoke))

    sub.add_parser("resources", help="list the resources and their filters").set_defaults(func=cmd_resources)
    sub.add_parser("stats", help="show the number of records").set_defaults(func=cmd_stats)

    p = sub.add_parser("parliament", help="show the House of Commons on a date")
    p.add_argument("--date", help="the date, yyyy-mm-dd, today's by default")
    p.add_argument("--compare-to", type=int, help="the election id the change is since, the latest general election by default")
    p.add_argument("--members", action="store_true", help="list the members too")
    p.set_defaults(func=cmd_parliament)
    sub.add_parser("clock", help="show the virtual date and time").set_defaults(func=cmd_clock)
    sub.add_parser("ballot", help="show your ballot in your constituency's open or next election").set_defaults(func=cmd_ballot)
    p = sub.add_parser("vote", help="vote in your constituency's open election")
    p.add_argument("candidate", nargs="?", help="the candidate's id or party code, see voters-cli ballot")
    p.add_argument("--spoil", action="store_true", help="spoil your ballot")
    p.set_defaults(func=cmd_vote)

    p = sub.add_parser("list", help="list a resource's records")
    p.add_argument("resource", type=resource_arg)
    p.add_argument("-f", "--filter", action="append", metavar="KEY=VALUE", help="filter, repeatable, see the resources command")
    p.add_argument("--page", type=int, default=0, help="page number, from 0")
    p.add_argument("--size", type=int, default=20, help="page size, default 20, maximum 500")
    p.add_argument("--sort", help="sort property and direction, e.g. name or registrationDate,desc")
    p.add_argument("--all", action="store_true", help="fetch every page")
    p.add_argument("--columns", help="comma separated columns for the table output")
    p.set_defaults(func=cmd_list)

    p = sub.add_parser("get", help="show a record")
    p.add_argument("resource", type=resource_arg)
    p.add_argument("id")
    p.set_defaults(func=cmd_get)

    for name, func, help_text in (("create", cmd_create, "create a record"),
                                  ("update", cmd_update, "change a record's fields, the others are kept")):
        p = sub.add_parser(name, help=help_text)
        p.add_argument("resource", type=resource_arg)
        if name == "update":
            p.add_argument("id")
        p.add_argument("--set", action="append", metavar="KEY=VALUE",
                       help="set a field, repeatable, KEY:=JSON sets a JSON value, e.g. died:=null")
        p.add_argument("--file", help="JSON file with the fields, - for stdin, --set values override it")
        p.set_defaults(func=func)

    p = sub.add_parser("delete", help="delete a record")
    p.add_argument("resource", type=resource_arg)
    p.add_argument("id")
    p.set_defaults(func=cmd_delete)
    return parser


def main(argv=None):
    args = build_parser().parse_args(argv)
    client = Client(args.url, args.ca_cert, args.insecure, args.token)
    try:
        args.func(client, args)
    except ApiError as e:
        print(f"Error: {e}", file=sys.stderr)
        return 1
    except (OSError, ValueError) as e:
        print(f"Error: {e}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
