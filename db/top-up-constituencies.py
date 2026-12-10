"""Makes sure every constituency has at least a minimum number of registered voters, 100, or 1000 if there are a
million or more citizens, see docs/spec/elections.md. For each constituency short of the minimum it reuses its
addresses, up to 3 voters each, invents addresses at its postcodes, invents postcodes if it has none, e.g. Northern
Ireland's, then adds adults, some of them married couples, and registers them there. It only fills shortfalls, so it
can be run again."""

import argparse
import math
import os
import random
import sys
from collections import Counter, defaultdict

import psycopg2
from psycopg2.extras import execute_values

from simclock import sim_today
from synthetic import (STREET_SUFFIXES, Generator, invent_postcode, load_street_names, outcodes_for)

VOTERS_PER_ADDRESS = 3


def connect():
    return psycopg2.connect(host=os.environ["PGHOST"], port=os.environ["PGPORT"], dbname=os.environ["PGDATABASE"],
                            user=os.environ["PGUSER"], password=os.environ["PGPASSWORD"])


def shortfalls(cur, target):
    """Each constituency's id, code, name, nation, TLA and living registered voters, for those below the target."""
    cur.execute("""
        SELECT c.id, c.code, c.name, c.nation, c.tla, count(ci.id)
        FROM constituencies c
        LEFT JOIN voter_constituencies vc ON vc.constituency_id = c.id
        LEFT JOIN citizen ci ON ci.id = vc.citizen_id AND ci.died IS NULL
        GROUP BY c.id ORDER BY c.id""")
    return [r for r in cur.fetchall() if r[5] < target]


def place_lookups(cur):
    """The most common place of each postcode's outward code, and of each constituency, from the existing addresses."""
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


def constituency_place(cur, gen, name):
    """A place named after the constituency, added if it doesn't exist."""
    cur.execute("INSERT INTO places (name, country_id) VALUES (%s, %s) ON CONFLICT (name, country_id) DO NOTHING",
                (name, gen.uk_country_id))
    cur.execute("SELECT id FROM places WHERE name = %s AND country_id = %s", (name, gen.uk_country_id))
    return cur.fetchone()[0]


def postcodes_of(cur, rng, code, nation, tla):
    """The constituency's postcodes, inventing 50 if it has none."""
    cur.execute('SELECT postcode FROM "con-postcodes" WHERE con_code = %s', (code,))
    postcodes = [r[0] for r in cur.fetchall()]
    if postcodes:
        return postcodes
    outcodes = outcodes_for(nation, tla, rng)
    invented = set()
    while len(invented) < 50:
        invented.add(invent_postcode(rng, outcodes))
    rows = execute_values(cur, 'INSERT INTO "con-postcodes" (postcode, con_code, invented) VALUES %s '
                               'ON CONFLICT (postcode) DO NOTHING RETURNING postcode',
                          [(p, code, True) for p in sorted(invented)], fetch=True)
    return [r[0] for r in rows]


def invent_addresses(cur, rng, streets, constituency_id, postcodes, place_for, count):
    """Invents count addresses at the postcodes, returning their ids."""
    cur.execute("SELECT DISTINCT postcode FROM addresses WHERE postcode = ANY(%s)", (postcodes,))
    used = {r[0] for r in cur.fetchall()}
    # Postcodes without addresses first
    order = [p for p in postcodes if p not in used] + [p for p in postcodes if p in used]
    rng.shuffle(order)
    order.sort(key=lambda p: p in used)
    ids = []
    attempts = 0
    while len(ids) < count and attempts < count * 5:
        attempts += 1
        postcode = order[len(ids) % len(order)]
        address = f"{rng.randint(1, 200)} {rng.choice(streets)} {rng.choice(STREET_SUFFIXES)}"
        cur.execute("""INSERT INTO addresses (address, place_id, postcode, constituency_id, invented)
                       VALUES (%s, %s, %s, %s, TRUE) ON CONFLICT (address, place_id, postcode) DO NOTHING RETURNING id""",
                    (address, place_for(postcode), postcode, constituency_id))
        row = cur.fetchone()
        if row:
            ids.append(row[0])
    return ids


def main():
    parser = argparse.ArgumentParser(description="Add voters to constituencies with fewer than the minimum.")
    parser.add_argument("--min-voters", type=int, default=100, help="The minimum voters per constituency (default 100)")
    parser.add_argument("--min-voters-large", type=int, default=1000,
                        help="The minimum if there are --large-population citizens or more (default 1000)")
    parser.add_argument("--large-population", type=int, default=1_000_000, help="Default 1,000,000 citizens")
    parser.add_argument("--street-names", default=os.path.join(os.path.dirname(__file__), "street-names.txt"))
    parser.add_argument("--random-seed", type=int, default=12345)
    args = parser.parse_args()

    conn = connect()
    streets = load_street_names(args.street_names)
    with conn.cursor() as cur:
        cur.execute("SELECT count(*) FROM citizen")
        citizens = cur.fetchone()[0]
        target = args.min_voters_large if citizens >= args.large_population else args.min_voters
        short = shortfalls(cur, target)
        print(f"{citizens} citizens, the minimum is {target} voters per constituency, {len(short)} constituencies are short")
        if not short:
            return
        today = sim_today(conn)
        by_outcode, by_constituency = place_lookups(cur)
    gen = Generator(conn, random.Random(args.random_seed), today)

    added_people = added_addresses = 0
    for constituency_id, code, name, nation, tla, voters in short:
        # Seeded by constituency, so the result doesn't depend on which others are short
        rng = random.Random(args.random_seed * 1000 + constituency_id)
        gen.rng = rng
        needed = target - voters
        with conn.cursor() as cur:
            # Existing addresses' spare places, up to VOTERS_PER_ADDRESS voters each
            cur.execute("""
                SELECT ac.address_id, count(v.id) FROM address_constituencies ac
                LEFT JOIN voters v ON v.address_id = ac.address_id
                WHERE ac.constituency_id = %s GROUP BY ac.address_id""", (constituency_id,))
            slots = [a for a, n in cur.fetchall() for _ in range(max(0, VOTERS_PER_ADDRESS - n))]
            rng.shuffle(slots)
            if len(slots) < needed:
                postcodes = postcodes_of(cur, rng, code, nation, tla)
                fallback = by_constituency.get(constituency_id) or constituency_place(cur, gen, name)
                place_for = lambda p: by_outcode.get(p[:-3]) or fallback
                new = invent_addresses(cur, rng, streets, constituency_id, postcodes, place_for,
                                       math.ceil((needed - len(slots)) / 2.3))
                added_addresses += len(new)
                # Fill the new addresses two or three at a time
                for address_id in new:
                    slots.extend([address_id] * rng.choice((2, 3)))
            # Households: married couples at one address, or single adults
            people, homes = [], []
            couples = []
            while len(people) < needed and slots:
                address_id = slots.pop()
                if needed - len(people) >= 2 and slots and slots[-1] == address_id and rng.random() < 0.5:
                    slots.pop()
                    husband = gen.new_person("M", 20, 85)
                    wife = gen.new_person("F", 20, 85)
                    couples.append((len(people), len(people) + 1))
                    people += [husband, wife]
                    homes += [address_id, address_id]
                else:
                    people.append(gen.new_person())
                    homes.append(address_id)
            if len(people) < needed:
                print(f"Warning: {name} is still {needed - len(people)} voters short, no more addresses", file=sys.stderr)
            gen.insert_people(cur, people)
            for h, w in couples:
                gen.marry(cur, people[h], people[w])
            gen.register(cur, [(p["citizen_id"], a, gen.registration_date(p["born"])) for p, a in zip(people, homes)])
        conn.commit()
        added_people += len(people)
    print(f"Added {added_people} voters and {added_addresses} addresses")


if __name__ == "__main__":
    main()
