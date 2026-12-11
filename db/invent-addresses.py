"""Invents addresses so a large population isn't crowded into the loaded ones: it adds addresses until there's one for
every --people-per-address of the --num-people, 2.4 by default, about the UK's average household. The new addresses
are spread over the constituencies by their number of postcodes, at those postcodes, a street name from
street-names.txt, and marked invented. Constituencies without postcodes, e.g. Northern Ireland's, get invented ones,
as top-up-constituencies.py does. It only adds what's missing, so it does nothing for a small population and can be
run again. Run after load-addresses.py and before load-voters.py, which chooses each person's address from them all."""

import argparse
import math
import os
import random
import sys
from collections import Counter, defaultdict

import psycopg2
from psycopg2.extras import execute_values

from synthetic import STREET_SUFFIXES, invent_postcode, load_street_names, outcodes_for

BATCH = 5000


def connect():
    return psycopg2.connect(host=os.environ["PGHOST"], port=os.environ["PGPORT"], dbname=os.environ["PGDATABASE"],
                            user=os.environ["PGUSER"], password=os.environ["PGPASSWORD"])


def uk_country_id(cur):
    cur.execute("SELECT id FROM countries WHERE name = 'United Kingdom'")
    row = cur.fetchone()
    if not row:
        sys.exit("Error: the UK isn't in the countries table")
    return row[0]


def place_lookups(cur):
    """The most common place of each postcode's outward code, and of each constituency, from the loaded addresses."""
    cur.execute("""
        SELECT left(postcode, length(postcode) - 3), place_id, count(*) FROM addresses
        WHERE postcode IS NOT NULL AND length(postcode) > 4 AND place_id IS NOT NULL GROUP BY 1, 2""")
    by_outcode = defaultdict(Counter)
    for outcode, place, n in cur.fetchall():
        by_outcode[outcode][place] += n
    cur.execute("""
        SELECT ac.constituency_id, a.place_id, count(*) FROM addresses a
        JOIN address_constituencies ac ON ac.address_id = a.id
        WHERE a.place_id IS NOT NULL AND ac.constituency_id IS NOT NULL GROUP BY 1, 2""")
    by_constituency = defaultdict(Counter)
    for constituency, place, n in cur.fetchall():
        by_constituency[constituency][place] += n
    return ({k: v.most_common(1)[0][0] for k, v in by_outcode.items()},
            {k: v.most_common(1)[0][0] for k, v in by_constituency.items()})


def constituency_place(cur, country_id, name):
    """A place named after the constituency, added if it doesn't exist."""
    cur.execute("INSERT INTO places (name, country_id) VALUES (%s, %s) ON CONFLICT (name, country_id) DO NOTHING",
                (name, country_id))
    cur.execute("SELECT id FROM places WHERE name = %s AND country_id = %s", (name, country_id))
    return cur.fetchone()[0]


def shares(total, weights):
    """total split in proportion to the weights, the remainders to the largest fractions, so they add up exactly."""
    whole = sum(weights.values())
    exact = {k: total * w / whole for k, w in weights.items()}
    counts = {k: math.floor(v) for k, v in exact.items()}
    for k in sorted(exact, key=lambda k: exact[k] - counts[k], reverse=True)[:total - sum(counts.values())]:
        counts[k] += 1
    return counts


def main():
    parser = argparse.ArgumentParser(description="Invent addresses for a large population.")
    parser.add_argument("--num-people", type=int, required=True, help="The number of people being loaded")
    parser.add_argument("--people-per-address", type=float, default=2.4, help="Default 2.4")
    parser.add_argument("--street-names", default=os.path.join(os.path.dirname(__file__), "street-names.txt"))
    parser.add_argument("--random-seed", type=int, default=12345)
    args = parser.parse_args()

    conn = connect()
    streets = load_street_names(args.street_names)
    with conn.cursor() as cur:
        cur.execute("SELECT count(*) FROM addresses")
        existing = cur.fetchone()[0]
        target = math.ceil(args.num_people / args.people_per_address)
        print(f"{existing} addresses, {target} wanted for {args.num_people} people at {args.people_per_address} each")
        if existing >= target:
            return
        cur.execute("""
            SELECT c.id, c.code, c.name, c.nation, c.tla, count(cp.postcode)
            FROM constituencies c LEFT JOIN "con-postcodes" cp ON cp.con_code = c.code
            GROUP BY c.id ORDER BY c.id""")
        constituencies = cur.fetchall()
        # Constituencies without postcodes count as having the median number
        counts = sorted(n for *_, n in constituencies if n)
        median = counts[len(counts) // 2] if counts else 1
        wanted = shares(target - existing, {c[0]: c[5] or median for c in constituencies})
        by_outcode, by_constituency = place_lookups(cur)
        country_id = uk_country_id(cur)

    added = 0
    for constituency_id, code, name, nation, tla, _ in constituencies:
        count = wanted[constituency_id]
        if count == 0:
            continue
        # Seeded by constituency, so each one's addresses don't depend on the others
        rng = random.Random(args.random_seed * 1000 + constituency_id)
        with conn.cursor() as cur:
            cur.execute('SELECT postcode FROM "con-postcodes" WHERE con_code = %s ORDER BY postcode', (code,))
            postcodes = [r[0] for r in cur.fetchall()]
            if not postcodes:
                outcodes = outcodes_for(nation, tla, rng)
                invented = set()
                while len(invented) < max(50, count // 20):
                    invented.add(invent_postcode(rng, outcodes))
                postcodes = sorted(invented)
                execute_values(cur, 'INSERT INTO "con-postcodes" (postcode, con_code, invented) VALUES %s '
                                    'ON CONFLICT (postcode) DO NOTHING', [(p, code, True) for p in postcodes])
            fallback = by_constituency.get(constituency_id) or constituency_place(cur, country_id, name)
            rows, seen = [], set()
            attempts = 0
            while len(rows) < count and attempts < count * 5:
                attempts += 1
                postcode = rng.choice(postcodes)
                place = by_outcode.get(postcode[:-3]) or fallback
                address = f"{rng.randint(1, 200)} {rng.choice(streets)} {rng.choice(STREET_SUFFIXES)}"
                if (address, place, postcode) in seen:
                    continue
                seen.add((address, place, postcode))
                rows.append((address, place, postcode, constituency_id))
            for i in range(0, len(rows), BATCH):
                inserted = execute_values(cur, """
                    INSERT INTO addresses (address, place_id, postcode, constituency_id, invented) VALUES %s
                    ON CONFLICT (address, place_id, postcode) DO NOTHING RETURNING id""",
                                          rows[i:i + BATCH], template="(%s, %s, %s, %s, TRUE)", fetch=True)
                added += len(inserted)
        conn.commit()
    print(f"Invented {added} addresses, {existing + added} in all")


if __name__ == "__main__":
    main()
