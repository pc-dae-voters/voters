import argparse
import os
import sys

import psycopg2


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


def main():
    parser = argparse.ArgumentParser(
        description="Add a user for each living citizen aged 18 or over, with the password password-<citizen id>, and "
                    "remove the users of citizens who have died, using the sync_citizen_users function in "
                    "db/users.sql.")
    parser.add_argument("--rounds", type=int, default=4,
                        help="the bcrypt cost of the password hashes, 4 to 31, default 4, the API rehashes a "
                             "password with its own cost when the user signs in")
    args = parser.parse_args()
    if not 4 <= args.rounds <= 31:
        parser.error("--rounds must be between 4 and 31")

    conn = get_db_connection()
    try:
        with conn, conn.cursor() as cursor:
            cursor.execute("SELECT added, removed FROM sync_citizen_users(%s)", (args.rounds,))
            added, removed = cursor.fetchone()
            cursor.execute("SELECT count(*) FROM users")
            total = cursor.fetchone()[0]
    except psycopg2.Error as e:
        print(f"Database error syncing the users: {e}", file=sys.stderr)
        sys.exit(1)
    finally:
        conn.close()
    print(f"Added {added} users and removed {removed}, there are {total} users")


if __name__ == "__main__":
    main()
