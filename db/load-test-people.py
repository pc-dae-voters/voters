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


# The chat scope, national READ in it lets a user use the chat service, see db/extras.sql
CHAT_SCOPE = "chat"


def all_roles_context(cursor):
    """Every role nationally in every scope but chat, see db/roles.sql and db/scopes.sql, the chat is only for the
    people whose entry says "chat": true."""
    cursor.execute("SELECT name FROM roles ORDER BY id")
    roles = [r[0] for r in cursor.fetchall()]
    cursor.execute("SELECT name FROM scopes ORDER BY id")
    return {"scopes": {s[0]: {"national": roles} for s in cursor.fetchall() if s[0] != CHAT_SCOPE}}


def chat_scope_exists(cursor):
    cursor.execute("SELECT 1 FROM scopes WHERE name = %s", (CHAT_SCOPE,))
    return cursor.fetchone() is not None


def wants_chat(person):
    """Whether the person's entry gives them the chat, "chat": true, default false."""
    chat = person.get("chat", False)
    if not isinstance(chat, bool):
        raise ValueError(f"{person.get('key')}'s chat must be true or false, not {chat!r}")
    return chat


def user_context(cursor, person, current, chat_scope):
    """The person's user's context: every role in every scope for admins, otherwise their current roles, with national
    READ in the chat scope if their entry says "chat": true, and without the chat scope if it doesn't."""
    if person.get("admin"):
        context = all_roles_context(cursor)
    else:
        context = dict(current or {})
        scopes = context.get("scopes")
        if isinstance(scopes, list):
            # A list of objects, which the API merges, see security/Grants.java
            merged = {}
            for entry in scopes:
                merged.update(entry)
            scopes = merged
        context["scopes"] = dict(scopes or {})
    scopes = context["scopes"]
    scopes.pop(CHAT_SCOPE, None)
    if wants_chat(person):
        if chat_scope:
            scopes[CHAT_SCOPE] = {"national": "READ"}
        else:
            print(f"Warning: there is no {CHAT_SCOPE} scope, so {person.get('key')} can't be given the chat, "
                  f"run bin/upgrade-db.sh", file=sys.stderr)
    if not scopes:
        del context["scopes"]
    return context


def add_user(cursor, citizen, person, rounds, chat_scope=True):
    """Adds the person's user, or renames the one sync_citizen_users added, marks it as a real person's, whose
    password the API keeps the same as the administrator's, makes admins administrators, and gives the chat to the
    people whose entry says "chat": true, and takes it away from the others."""
    username = person.get("username") or str(citizen)
    cursor.execute("SELECT id, username, context FROM users WHERE citizen_id = %s", (citizen,))
    row = cursor.fetchone()
    if row:
        user_id, current, current_context = row
        context = user_context(cursor, person, current_context, chat_scope)
        if current != username:
            cursor.execute("UPDATE users SET username = %s WHERE id = %s", (username, user_id))
        if context != (current_context or {}):
            cursor.execute("UPDATE users SET context = %s WHERE id = %s", (Json(context), user_id))
        cursor.execute("UPDATE users SET real_person = TRUE WHERE id = %s AND NOT real_person", (user_id,))
        return False
    context = user_context(cursor, person, None, chat_scope)
    cursor.execute("""
        INSERT INTO users (username, citizen_id, password, context, real_person)
        VALUES (%s, %s, crypt(%s, gen_salt('bf', %s)), %s, TRUE)""",
                   (username, citizen, f"password-{citizen}", rounds, Json(context)))
    return True


def password_note(citizen):
    return (f", password password-{citizen}, or the administrator's once the API sets it, "
            f"when VOTERS_ADMIN_PASSWORD is set")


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

        chat_scope = chat_scope_exists(cursor)
        for person in people:
            citizen = citizens[person["key"]]
            added = add_user(cursor, citizen, person, rounds, chat_scope)
            username = person.get("username") or citizen
            print(f"{person['firstName']} {person['surname']}: citizen {citizen}, username {username}"
                  f"{', administrator' if person.get('admin') else ''}"
                  f"{', chat' if wants_chat(person) and chat_scope else ''}"
                  f"{password_note(citizen) if added else ''}")


def main():
    parser = argparse.ArgumentParser(
        formatter_class=argparse.RawDescriptionHelpFormatter,
        description="Add the known test people in a JSON file, e.g. /data/test-people.json, with their addresses, "
                    "births, marriages, voter registrations and users. People who already exist, found by their name "
                    "and date of birth, are kept, so it can be run again.",
        epilog="""Each person's entry in "people" may also have:
  "username": "<name>"  their user's username, default their citizen id
  "admin": true         every role nationally in every scope but chat, default false
  "chat": true          may use the chat service, national READ in the chat scope, default false.
                        The chat runs on a personal Claude subscription, which mustn't be shared,
                        so only give it to the subscription's owner

Their users are marked as real people's, users.real_person: when VOTERS_ADMIN_PASSWORD is set, the
API keeps their passwords the same as the administrator's, otherwise they're password-<citizen id>.""")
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
