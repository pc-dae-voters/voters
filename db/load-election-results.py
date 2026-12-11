"""Loads a general election's results by constituency, e.g. data/2024-results-by-constituency.csv, the House of
Commons Library's format, as a DECLARED election, see docs/spec/elections.md:

- the results' ONS IDs, GSS codes, are matched to the constituencies through parl_constituencies_2025.csv's gss_code
  and short_code, the constituencies' code, they aren't stored
- each winner, the member, is a new citizen, with their name and gender, born 30 to 65 years before polling day, and
  registered as a voter in the constituency they represent
- each other party with votes has a candidate, an eligible voter in the constituency chosen at random
- the combined other candidates are independents, none with more votes than the runner up, so every majority matches
- the invalid votes are the INVALID candidate's

Run after top-up-constituencies.py, so every constituency has voters to choose candidates from. An election already
loaded on the date is kept, unless --replace, which reloads it, keeping its members' citizens."""

import argparse
import csv
import os
import random
import sys
from datetime import datetime, time, timedelta

import psycopg2
from psycopg2.extras import execute_values

from simclock import sim_today
from synthetic import Generator, add_years, dob_for_age, random_date

# The results' party columns and their party codes
PARTY_COLUMNS = {"Con": "CON", "Lab": "LAB", "LD": "LD", "RUK": "RUK", "Green": "GREEN", "SNP": "SNP", "PC": "PC",
                 "DUP": "DUP", "SF": "SF", "SDLP": "SDLP", "UUP": "UUP", "APNI": "APNI"}
# The winners' parties that aren't columns, in "Of which other winner"
OTHER_WINNERS = {"Ind": "IND", "Spk": "SPK", "TUV": "TUV"}


def connect():
    return psycopg2.connect(host=os.environ["PGHOST"], port=os.environ["PGPORT"], dbname=os.environ["PGDATABASE"],
                            user=os.environ["PGUSER"], password=os.environ["PGPASSWORD"])


def name_id(cur, table, name, gender=None):
    """The id of the first name or surname, added if it doesn't exist."""
    if table == "first_names":
        cur.execute("INSERT INTO first_names (name, gender) VALUES (%s, %s) ON CONFLICT (name) DO NOTHING", (name, gender))
    else:
        cur.execute("INSERT INTO surnames (name) VALUES (%s) ON CONFLICT (name) DO NOTHING", (name,))
    cur.execute(f"SELECT id FROM {table} WHERE name = %s", (name,))
    return cur.fetchone()[0]


def split_others(rng, remainder, runner_up, first):
    """Splits the other candidates' combined votes into independents' votes, the first, if given, being the runner up's,
    and none more than the cap, so the published majority holds."""
    shares = []
    if first and remainder >= first:
        shares.append(first)
        remainder -= first
        cap = first
    else:
        cap = max(1, runner_up - 1)
    while remainder > 0:
        share = min(remainder, cap, rng.randint(max(1, cap // 3), cap))
        shares.append(share)
        remainder -= share
    return shares


class Loader:

    def __init__(self, conn, gen, rng, election_date):
        self.conn = conn
        self.gen = gen
        self.rng = rng
        self.election_date = election_date
        self.used = set()  # Candidates' citizens, a citizen stands once in an election

    def eligible_voters(self, cur, constituency_id, count):
        """Up to count eligible voters in the constituency who aren't candidates yet: alive, at least 18 and registered
        on polling day, British or naturalised, and not test people."""
        cur.execute("""
            SELECT vc.citizen_id FROM voter_constituencies vc
            JOIN citizen c ON c.id = vc.citizen_id AND c.died IS NULL
            JOIN citizen_status s ON s.id = c.status_id AND s.code IN ('B', 'N')
            JOIN births b ON b.citizen_id = c.id AND b.date <= %s
            WHERE vc.constituency_id = %s AND vc.registration_date <= %s
              AND NOT EXISTS (SELECT 1 FROM sim_excluded_citizens x WHERE x.citizen_id = c.id)""",
                    (add_years(self.election_date, -18), constituency_id, self.election_date))
        pool = [r[0] for r in cur.fetchall() if r[0] not in self.used]
        chosen = self.rng.sample(pool, min(count, len(pool)))
        if len(chosen) < count:
            chosen += self.new_voters(cur, constituency_id, count - len(chosen))
        self.used.update(chosen)
        return chosen

    def address_in(self, cur, constituency_id):
        cur.execute("SELECT address_id FROM address_constituencies WHERE constituency_id = %s", (constituency_id,))
        addresses = [r[0] for r in cur.fetchall()]
        if not addresses:
            raise RuntimeError(f"Constituency {constituency_id} has no addresses, run top-up-constituencies.py first")
        return self.rng.choice(addresses)

    def new_voters(self, cur, constituency_id, count):
        """New British voters in the constituency, registered before polling day, if it hasn't enough."""
        people = [self.gen.new_person(min_age=25, max_age=70, on=self.election_date) for _ in range(count)]
        for p in people:
            p["status"] = "B"
        ids = self.gen.insert_people(cur, people)
        self.gen.register(cur, [(p["citizen_id"], self.address_in(cur, constituency_id),
                                 self.gen.registration_date(p["born"], self.election_date)) for p in people])
        return ids

    def member(self, cur, row, constituency_id, previous):
        """The winner's citizen, the one loaded before for the constituency if it has the same name, otherwise added,
        with a birth record and a voter registration in the constituency."""
        first, last = row["Member first name"].strip(), row["Member surname"].strip()
        gender = {"Male": "M", "Female": "F"}.get(row["Member gender"].strip(), self.rng.choice("MF"))
        if previous:
            cur.execute("""SELECT c.id FROM citizen c JOIN first_names f ON f.id = c.first_name_id
                           JOIN surnames s ON s.id = c.surname_id
                           WHERE c.id = %s AND f.name = %s AND s.name = %s""", (previous, first, last))
            if cur.fetchone():
                self.used.add(previous)
                return previous
        person = {"gender": gender, "first_name_id": name_id(cur, "first_names", first, gender),
                  "surname_id": name_id(cur, "surnames", last),
                  "born": dob_for_age(self.rng, self.election_date, 30, 65),
                  "place_id": self.rng.choice(self.gen.uk_places), "status": "B"}
        citizen_id = self.gen.insert_people(cur, [person])[0]
        self.gen.register(cur, [(citizen_id, self.address_in(cur, constituency_id),
                                 random_date(self.rng, add_years(person["born"], 18), self.election_date))])
        self.used.add(citizen_id)
        return citizen_id


def main():
    parser = argparse.ArgumentParser(description="Load a general election's results by constituency.")
    parser.add_argument("--results-csv", required=True, help="e.g. /data/2024-results-by-constituency.csv")
    parser.add_argument("--constituencies-csv", required=True, help="parl_constituencies_2025.csv, for the GSS codes")
    parser.add_argument("--election-date", default="2024-07-04")
    parser.add_argument("--name", default="General election 2024")
    parser.add_argument("--replace", action="store_true", help="Reload the election if it's already loaded")
    parser.add_argument("--random-seed", type=int, default=12345)
    args = parser.parse_args()

    election_date = datetime.strptime(args.election_date, "%Y-%m-%d").date()
    rng = random.Random(args.random_seed)
    with open(args.constituencies_csv, encoding="utf-8-sig") as f:
        gss = {r["gss_code"]: r["short_code"] for r in csv.DictReader(f) if r.get("gss_code")}
    with open(args.results_csv, encoding="utf-8-sig") as f:
        rows = list(csv.DictReader(f))

    conn = connect()
    with conn.cursor() as cur:
        cur.execute("SELECT code, id FROM constituencies")
        constituencies = dict(cur.fetchall())
        cur.execute("SELECT code FROM parties")
        parties = {r[0] for r in cur.fetchall()}
        missing = (set(PARTY_COLUMNS.values()) | set(OTHER_WINNERS.values()) | {"INVALID"}) - parties
        if missing:
            print(f"Error: the parties table has no {', '.join(sorted(missing))}, see db/parties.sql", file=sys.stderr)
            sys.exit(1)

        cur.execute("SELECT id FROM elections WHERE election_date = %s AND type = 'NATIONAL'", (election_date,))
        existing = cur.fetchone()
        previous = {}
        if existing and not args.replace:
            print(f"The {election_date} election is already loaded, election {existing[0]}, use --replace to reload it")
            return
        if existing:
            cur.execute("""SELECT ct.constituency_id, c.citizen_id FROM contests ct
                           JOIN candidates c ON c.id = ct.winner_candidate_id WHERE ct.election_id = %s""", (existing[0],))
            previous = dict(cur.fetchall())
            cur.execute("DELETE FROM elections WHERE id = %s", (existing[0],))

        declared = datetime.combine(election_date + timedelta(days=1), time(4, 0))
        cur.execute("""INSERT INTO elections (name, election_date, type, status, opened_at, closed_at, declared_at, created_by, created)
                       VALUES (%s, %s, 'NATIONAL', 'DECLARED', %s, %s, %s, 'loader', %s) RETURNING id""",
                    (args.name, election_date, datetime.combine(election_date, time(7, 0)),
                     datetime.combine(election_date, time(22, 0)), declared, datetime.combine(election_date, time(0, 0))))
        election_id = cur.fetchone()[0]

    loader = Loader(conn, Generator(conn, rng, sim_today(conn)), rng, election_date)
    warnings = 0
    for row in rows:
        code = gss.get(row["ONS ID"])
        constituency_id = constituencies.get(code)
        if constituency_id is None:
            print(f"Error: {row['Constituency name']} ({row['ONS ID']}) has no constituency", file=sys.stderr)
            sys.exit(1)
        with conn.cursor() as cur:
            cur.execute("INSERT INTO contests (election_id, constituency_id, electorate) VALUES (%s, %s, %s) RETURNING id",
                        (election_id, constituency_id, int(row["Electorate"])))
            contest_id = cur.fetchone()[0]

            first = row["First party"].strip()
            winner_party = PARTY_COLUMNS.get(first) or OTHER_WINNERS.get(first)
            if winner_party is None:
                print(f"Error: {row['Constituency name']}'s winner's party {first} is unknown", file=sys.stderr)
                sys.exit(1)
            other_winner = int(row["Of which other winner"])
            winner_votes = int(row[first]) if first in PARTY_COLUMNS else other_winner
            runner_up = winner_votes - int(row["Majority"])

            # (party, votes) of the losing candidates
            losers = [(party, int(row[column])) for column, party in PARTY_COLUMNS.items()
                      if int(row[column]) > 0 and not (column == first)]
            second = row["Second party"].strip()
            remainder = int(row["All other candidates"]) - other_winner
            if remainder > 0:
                runner_up_is_other = second not in PARTY_COLUMNS and second != first
                losers += [("IND", v) for v in split_others(rng, remainder, runner_up,
                                                            runner_up if runner_up_is_other else None)]

            member = loader.member(cur, row, constituency_id, previous.get(constituency_id))
            others = loader.eligible_voters(cur, constituency_id, len(losers))
            rows_ = [(contest_id, winner_party, member, winner_votes, "loader")]
            rows_ += [(contest_id, party, citizen, votes, "loader") for (party, votes), citizen in zip(losers, others)]
            rows_.append((contest_id, "INVALID", None, int(row["Invalid votes"]), "loader"))
            ids = execute_values(cur, "INSERT INTO candidates (contest_id, party_code, citizen_id, votes, nominated_by) "
                                      "VALUES %s RETURNING id", rows_, fetch=True)
            cur.execute("UPDATE contests SET winner_candidate_id = %s WHERE id = %s", (ids[0][0], contest_id))

            # Checks: the votes add up, and the winner's lead is the published majority
            valid = sum(v for _, _, _, v, _ in rows_[:-1])
            lead = winner_votes - max((v for _, v in losers), default=0)
            if valid != int(row["Valid votes"]) or lead != int(row["Majority"]):
                warnings += 1
                print(f"Warning: {row['Constituency name']}: valid votes {valid}, expected {row['Valid votes']}, "
                      f"majority {lead}, expected {row['Majority']}", file=sys.stderr)
        conn.commit()

    with conn.cursor() as cur:
        cur.execute("""SELECT c.party_code, count(*) FROM contests ct JOIN candidates c ON c.id = ct.winner_candidate_id
                       WHERE ct.election_id = %s GROUP BY 1 ORDER BY 2 DESC, 1""", (election_id,))
        seats = ", ".join(f"{p} {n}" for p, n in cur.fetchall())
    print(f"Loaded {args.name}, election {election_id}, {len(rows)} contests, {warnings} warnings. Seats: {seats}")


if __name__ == "__main__":
    main()
