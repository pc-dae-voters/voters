"""Shared generation of synthetic people, addresses and postcodes for the loaders that add to a loaded database, e.g.
top-up-constituencies.py and load-election-results.py. It follows load-synthetic-people.py's rules: names by gender
from the first_names and surnames tables, a birth place from the places table, British citizens if born in the UK,
otherwise 90% naturalised and 10% foreign nationals, and the wife taking the husband's surname on marriage, recorded as
a citizen change. The simulator's Go workers mirror these rules."""

import json
import random
import string
import sys
from datetime import date, timedelta

from psycopg2.extras import execute_values

# The street names invented addresses use, see street-names.txt
STREET_SUFFIXES = ["Road", "Street", "Lane", "Avenue", "Close", "Drive", "Way", "Gardens", "Crescent", "Grove", "Place",
                   "Terrace", "Court", "Rise", "View", "Walk", "Mews", "Park", "Hill", "Green"]


def load_street_names(path):
    with open(path, encoding="utf-8") as f:
        return [line.strip() for line in f if line.strip() and not line.startswith("#")]


def age_on(born, day):
    return day.year - born.year - ((day.month, day.day) < (born.month, born.day))


def add_years(day, years):
    try:
        return day.replace(year=day.year + years)
    except ValueError:  # 29 February
        return day.replace(year=day.year + years, day=28)


def random_date(rng, start, end):
    """A random date from start to end inclusive, start if end is before it."""
    days = (end - start).days
    return start if days <= 0 else start + timedelta(days=rng.randint(0, days))


def dob_for_age(rng, day, min_age, max_age):
    """A date of birth for someone aged min_age to max_age on day."""
    return random_date(rng, add_years(day, -(max_age + 1)) + timedelta(days=1), add_years(day, -min_age))


class Generator:
    """Generates people with the names, places and statuses in the database."""

    def __init__(self, conn, rng, today):
        self.conn = conn
        self.rng = rng
        self.today = today
        with conn.cursor() as cur:
            cur.execute("SELECT id, gender FROM first_names")
            names = cur.fetchall()
            self.first_names = {
                "M": [i for i, g in names if g == "M"] or [i for i, g in names if g not in ("M", "F")],
                "F": [i for i, g in names if g == "F"] or [i for i, g in names if g not in ("M", "F")],
            }
            cur.execute("SELECT id FROM surnames")
            self.surnames = [r[0] for r in cur.fetchall()]
            cur.execute("SELECT id FROM countries WHERE name = 'United Kingdom'")
            self.uk_country_id = cur.fetchone()[0]
            cur.execute("SELECT id, country_id FROM places")
            self.places = cur.fetchall()
            self.uk_places = [p for p, c in self.places if c == self.uk_country_id] or [p for p, _ in self.places]
            cur.execute("SELECT code, id FROM citizen_status")
            self.status_ids = dict(cur.fetchall())
        if not (self.first_names["M"] and self.first_names["F"] and self.surnames and self.places):
            print("Error: the first_names, surnames and places tables must be loaded first", file=sys.stderr)
            sys.exit(1)

    def birth_place_and_status(self):
        place_id, country_id = self.rng.choice(self.places)
        if country_id == self.uk_country_id:
            return place_id, "B"
        return place_id, "N" if self.rng.random() < 0.9 else "F"

    def new_person(self, gender=None, min_age=18, max_age=90, on=None):
        """A person's details, not yet inserted: gender, first name id, surname id, date of birth, birth place id and
        status code."""
        gender = gender or self.rng.choice("MF")
        place_id, status = self.birth_place_and_status()
        return {
            "gender": gender,
            "first_name_id": self.rng.choice(self.first_names[gender]),
            "surname_id": self.rng.choice(self.surnames),
            "born": dob_for_age(self.rng, on or self.today, min_age, max_age),
            "place_id": place_id,
            "status": status,
        }

    def insert_people(self, cur, people):
        """Inserts the people's citizen and birth records, returning their citizen ids in order."""
        if not people:
            return []
        rows = execute_values(cur, "INSERT INTO citizen (status_id, surname_id, first_name_id, gender) VALUES %s RETURNING id",
                              [(self.status_ids[p["status"]], p["surname_id"], p["first_name_id"], p["gender"]) for p in people],
                              fetch=True)
        ids = [r[0] for r in rows]
        execute_values(cur, "INSERT INTO births (citizen_id, surname_id, first_name_id, gender, date, place_id) VALUES %s",
                       [(i, p["surname_id"], p["first_name_id"], p["gender"], p["born"], p["place_id"]) for i, p in zip(ids, people)])
        for i, p in zip(ids, people):
            p["citizen_id"] = i
        return ids

    def marry(self, cur, husband, wife):
        """Marries the two inserted people, the wife takes the husband's surname, recorded as a citizen change."""
        youngest = max(husband["born"], wife["born"])
        married = random_date(self.rng, add_years(youngest, 18), self.today)
        cur.execute("INSERT INTO marriages (partner1_id, partner2_id, married_date) VALUES (%s, %s, %s)",
                    (husband["citizen_id"], wife["citizen_id"], married))
        if wife["surname_id"] != husband["surname_id"]:
            cur.execute("UPDATE citizen SET surname_id = %s WHERE id = %s", (husband["surname_id"], wife["citizen_id"]))
            details = {"change_type": "name_change", "reason": "marriage",
                       "old_values": {"surname_id": wife["surname_id"]}, "new_values": {"surname_id": husband["surname_id"]},
                       "marriage_partner_id": husband["citizen_id"], "marriage_date": married.isoformat()}
            cur.execute("INSERT INTO citizen_changes (citizen_id, change_date, details) VALUES (%s, %s, %s)",
                        (wife["citizen_id"], married, json.dumps(details)))
            wife["surname_id"] = husband["surname_id"]

    def registration_date(self, born, until=None):
        """A registration date from the person's 18th birthday to until, by default today."""
        return random_date(self.rng, add_years(born, 18), until or self.today)

    def register(self, cur, registrations):
        """Registers voters, (citizen id, address id, registration date), with 90% on the open register."""
        if registrations:
            execute_values(cur, "INSERT INTO voters (citizen_id, address_id, open_register, registration_date) VALUES %s",
                           [(c, a, self.rng.random() < 0.9, d) for c, a, d in registrations])


def invent_postcode(rng, outcodes):
    """A postcode in one of the outward codes, e.g. BT41 → BT413XY, without the space, as the addresses store them."""
    letters = "ABDEFGHJLNPQRSTUWXYZ"  # the letters inward codes use
    return f"{rng.choice(outcodes)}{rng.randint(0, 9)}{rng.choice(letters)}{rng.choice(letters)}"


def outcodes_for(nation, tla, rng):
    """Outward codes for a constituency with no postcodes: Northern Ireland's BT1 to BT94, otherwise made from its
    three letter code, which may not be a real postcode area."""
    if nation == "Northern Ireland":
        return [f"BT{n}" for n in rng.sample(range(1, 95), 5)]
    area = "".join(ch for ch in (tla or "ZZ") if ch in string.ascii_uppercase)[:2] or "ZZ"
    return [f"{area}{n}" for n in rng.sample(range(1, 99), 3)]
