import argparse
import json
import os
import sys
from datetime import date

import psycopg2
from psycopg2.extras import Json


def get_db_connection():
    """Establishes a database connection using environment variables."""
    try:
        return psycopg2.connect(
            host=os.environ['PGHOST'],
            port=os.environ['PGPORT'],
            dbname=os.environ['PGDATABASE'],
            user=os.environ['PGUSER'],
            password=os.environ['PGPASSWORD']
        )
    except KeyError as e:
        print(f"Error: Environment variable {e} not set.")
        raise
    except psycopg2.OperationalError as e:
        print(f"Error: Database connection failed: {e}")
        raise


def normalize_postcode(postcode):
    """Postcodes are stored in upper case without spaces, see load-addresses.py."""
    return postcode.upper().replace(" ", "")


def find_or_add(cursor, select_sql, select_args, insert_sql, insert_args):
    """The id of the row the select finds, adding it with the insert if there isn't one."""
    cursor.execute(select_sql, select_args)
    row = cursor.fetchone()
    if row:
        return row[0]
    cursor.execute(insert_sql, insert_args)
    return cursor.fetchone()[0]


def uk_country_id(cursor):
    cursor.execute("SELECT id FROM countries WHERE name = 'United Kingdom'")
    row = cursor.fetchone()
    if not row:
        raise ValueError("The United Kingdom is not in the countries table, run load-places.py first")
    return row[0]


def place_id(cursor, name, country_id):
    return find_or_add(cursor,
                       "SELECT id FROM places WHERE name = %s AND country_id = %s", (name, country_id),
                       "INSERT INTO places (name, country_id) VALUES (%s, %s) RETURNING id", (name, country_id))


def address_id(cursor, address, country_id):
    place = place_id(cursor, address["place"], country_id)
    postcode = normalize_postcode(address["postcode"])
    cursor.execute('SELECT 1 FROM "con-postcodes" WHERE postcode = %s', (postcode,))
    if not cursor.fetchone():
        if address.get("constituencyCode"):
            # E.g. a data subset without the postcode
            cursor.execute('INSERT INTO "con-postcodes" (postcode, con_code) VALUES (%s, %s)',
                           (postcode, address["constituencyCode"]))
        else:
            print(f"Warning: postcode {address['postcode']} is not in the con-postcodes table, so "
                  f"{address['address']} is in no constituency", file=sys.stderr)
    return find_or_add(cursor,
                       "SELECT id FROM addresses WHERE address = %s AND place_id = %s AND postcode = %s",
                       (address["address"], place, postcode),
                       "INSERT INTO addresses (address, place_id, postcode, country_id) VALUES (%s, %s, %s, %s) RETURNING id",
                       (address["address"], place, postcode, country_id))


def first_name_id(cursor, name, gender):
    return find_or_add(cursor,
                       "SELECT id FROM first_names WHERE lower(name) = lower(%s)", (name,),
                       "INSERT INTO first_names (name, gender) VALUES (%s, %s) RETURNING id", (name, gender))


def surname_id(cursor, name):
    return find_or_add(cursor,
                       "SELECT id FROM surnames WHERE lower(name) = lower(%s)", (name,),
                       "INSERT INTO surnames (name) VALUES (%s) RETURNING id", (name,))


def citizen_id(cursor, person, born):
    """The person's citizen, found by their name and date of birth, added with a birth record if they don't exist."""
    first = first_name_id(cursor, person["firstName"], person["gender"])
    last = surname_id(cursor, person["surname"])
    cursor.execute("""
        SELECT c.id FROM citizen c JOIN births b ON b.citizen_id = c.id
        WHERE c.first_name_id = %s AND c.surname_id = %s AND b.date = %s
        ORDER BY c.id LIMIT 1""", (first, last, born))
    row = cursor.fetchone()
    if row:
        return row[0], False
    cursor.execute("SELECT id FROM citizen_status WHERE code = 'B'")
    status = cursor.fetchone()[0]
    cursor.execute("INSERT INTO citizen (status_id, surname_id, first_name_id, gender) VALUES (%s, %s, %s, %s) RETURNING id",
                   (status, last, first, person["gender"]))
    return cursor.fetchone()[0], True


def record_surname_change(cursor, person, citizen, spouse, married):
    """Records the person's change of surname on marriage, if their birth surname differs."""
    if not person.get("birthSurname") or person["birthSurname"].lower() == person["surname"].lower():
        return
    details = Json({
        "change_type": "name_change",
        "reason": "marriage",
        "old_values": {"surname_id": surname_id(cursor, person["birthSurname"])},
        "new_values": {"surname_id": surname_id(cursor, person["surname"])},
        "marriage_partner_id": spouse,
        "marriage_date": married,
    })
    cursor.execute("""
        SELECT id FROM citizen_changes
        WHERE citizen_id = %s AND details->>'reason' = 'marriage' AND (details->>'marriage_partner_id')::int = %s""",
                   (citizen, spouse))
    row = cursor.fetchone()
    if row:
        cursor.execute("UPDATE citizen_changes SET change_date = %s, details = %s WHERE id = %s", (married, details, row[0]))
    else:
        cursor.execute("INSERT INTO citizen_changes (citizen_id, change_date, details) VALUES (%s, %s, %s)",
                       (citizen, married, details))


def all_roles_context(cursor):
    """Every role nationally in every scope, see db/roles.sql and db/scopes.sql."""
    cursor.execute("SELECT name FROM roles ORDER BY id")
    roles = [r[0] for r in cursor.fetchall()]
    cursor.execute("SELECT name FROM scopes ORDER BY id")
    return {"scopes": {s[0]: {"national": roles} for s in cursor.fetchall()}}


def add_user(cursor, citizen, person, rounds):
    """Adds the person's user, or renames the one sync_citizen_users added, and makes admins administrators."""
    username = person.get("username") or str(citizen)
    context = all_roles_context(cursor) if person.get("admin") else None
    cursor.execute("SELECT id, username FROM users WHERE citizen_id = %s", (citizen,))
    row = cursor.fetchone()
    if row:
        user_id, current = row
        if current != username:
            cursor.execute("UPDATE users SET username = %s WHERE id = %s", (username, user_id))
        if context is not None:
            cursor.execute("UPDATE users SET context = %s WHERE id = %s", (Json(context), user_id))
        return False
    cursor.execute("""
        INSERT INTO users (username, citizen_id, password, context)
        VALUES (%s, %s, crypt(%s, gen_salt('bf', %s)), %s)""",
                   (username, citizen, f"password-{citizen}", rounds, Json(context or {})))
    return True


def load(conn, people_file, rounds):
    with open(people_file, encoding="utf-8") as f:
        data = json.load(f)
    addresses = data.get("addresses", {})
    people = data.get("people", [])
    with conn, conn.cursor() as cursor:
        country = uk_country_id(cursor)
        citizens = {}
        borns = {}
        for person in people:
            born = date.fromisoformat(person["born"])
            borns[person["key"]] = born
            citizens[person["key"]], added = citizen_id(cursor, person, born)
            if added:
                print(f"Added {person['firstName']} {person['surname']}, citizen {citizens[person['key']]}")

        for person in people:
            citizen = citizens[person["key"]]
            # The birth record, corrected to the file's details if it's changed
            place = place_id(cursor, person["birthPlace"], country) if person.get("birthPlace") else None
            birth = (first_name_id(cursor, person["firstName"], person["gender"]),
                     surname_id(cursor, person.get("birthSurname", person["surname"])), person["gender"], place,
                     citizens.get(person.get("father")), citizens.get(person.get("mother")))
            cursor.execute("SELECT id FROM births WHERE citizen_id = %s ORDER BY id LIMIT 1", (citizen,))
            row = cursor.fetchone()
            if row:
                cursor.execute("""
                    UPDATE births SET first_name_id = %s, surname_id = %s, gender = %s, place_id = %s, father_id = %s,
                    mother_id = %s WHERE id = %s""", birth + (row[0],))
            else:
                cursor.execute("""
                    INSERT INTO births (first_name_id, surname_id, gender, place_id, father_id, mother_id, citizen_id, date)
                    VALUES (%s, %s, %s, %s, %s, %s, %s, %s)""", birth + (citizen, borns[person["key"]]))

            # Registered to vote at their address, from their 18th birthday
            if person.get("address"):
                address = address_id(cursor, addresses[person["address"]], country)
                born = borns[person["key"]]
                cursor.execute("SELECT id, address_id FROM voters WHERE citizen_id = %s", (citizen,))
                voter = cursor.fetchone()
                if not voter:
                    try:
                        registered = born.replace(year=born.year + 18)
                    except ValueError:
                        registered = date(born.year + 18, 3, 1)  # born on 29 February
                    cursor.execute("INSERT INTO voters (citizen_id, address_id, open_register, registration_date) "
                                   "VALUES (%s, %s, FALSE, %s)", (citizen, address, registered))
                elif voter[1] != address:
                    cursor.execute("UPDATE voters SET address_id = %s WHERE id = %s", (address, voter[0]))

        people_by_key = {p["key"]: p for p in people}
        for marriage in data.get("marriages", []):
            p1, p2 = (citizens[k] for k in marriage["partners"])
            cursor.execute("""
                SELECT id FROM marriages
                WHERE (partner1_id = %s AND partner2_id = %s) OR (partner1_id = %s AND partner2_id = %s)""",
                           (p1, p2, p2, p1))
            row = cursor.fetchone()
            if row:
                cursor.execute("UPDATE marriages SET married_date = %s, divorced_date = %s WHERE id = %s",
                               (marriage["married"], marriage.get("divorced"), row[0]))
            else:
                cursor.execute("INSERT INTO marriages (partner1_id, partner2_id, married_date, divorced_date) "
                               "VALUES (%s, %s, %s, %s)", (p1, p2, marriage["married"], marriage.get("divorced")))
            # A partner who took their spouse's surname, recorded as load-synthetic-people.py does
            for key, spouse in zip(marriage["partners"], reversed(marriage["partners"])):
                record_surname_change(cursor, people_by_key[key], citizens[key], citizens[spouse], marriage["married"])

        # The simulator never acts for the test people, e.g. votes for them or moves them, see db/sim.sql
        cursor.execute("SELECT to_regclass('public.sim_excluded_citizens') IS NOT NULL")
        if cursor.fetchone()[0]:
            for person in people:
                cursor.execute("INSERT INTO sim_excluded_citizens (citizen_id, reason) VALUES (%s, 'test person') "
                               "ON CONFLICT (citizen_id) DO NOTHING", (citizens[person["key"]],))

        for person in people:
            citizen = citizens[person["key"]]
            added = add_user(cursor, citizen, person, rounds)
            username = person.get("username") or citizen
            print(f"{person['firstName']} {person['surname']}: citizen {citizen}, username {username}"
                  f"{', administrator' if person.get('admin') else ''}"
                  f"{f', password password-{citizen}' if added else ''}")


def main():
    parser = argparse.ArgumentParser(
        description="Add the known test people in a JSON file, e.g. /data/test-people.json, with their addresses, "
                    "births, marriages, voter registrations and users. People who already exist, found by their name "
                    "and date of birth, are kept, so it can be run again.")
    parser.add_argument("--people-file", default="/data/test-people.json", help="the test people, default /data/test-people.json")
    parser.add_argument("--rounds", type=int, default=4, help="the bcrypt cost of new users' passwords, default 4")
    args = parser.parse_args()

    conn = get_db_connection()
    try:
        load(conn, args.people_file, args.rounds)
    except (OSError, ValueError, KeyError, psycopg2.Error) as e:
        print(f"Error loading the test people from {args.people_file}: {e}", file=sys.stderr)
        sys.exit(1)
    finally:
        conn.close()


if __name__ == "__main__":
    main()
