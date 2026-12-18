"""Loads the postcode to constituency map, the con-postcodes table, from a CSV file with postcode and short_code columns.

It commits every --batch-size rows, so the rows loaded so far survive a failure and other sessions, e.g.
bin/load-status.sh, see the count grow. A row the database rejects is skipped on its own, with a savepoint, rather than
undoing the batch. Rows without a postcode or constituency code, e.g. non-geographic postcodes, are skipped: the first
few are shown as examples, then only a count, and a summary at the end.
"""

import argparse
import csv
import os
import sys

import psycopg2

CSV_POSTCODE_COL = 'postcode'
CSV_CON_CODE_COL = 'short_code'
BATCH_SIZE = 5000
# How many skipped rows to show as examples, the rest are only counted
WARNING_EXAMPLES = 10
# Abort after more rows than this were rejected by the database
MAX_ERRORS = 100
# Report progress every this many rows read
PROGRESS_EVERY = 100000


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
        print(f"Error: Environment variable {e} not set.", file=sys.stderr)
        raise
    except psycopg2.OperationalError as e:
        print(f"Error: Database connection failed: {e}", file=sys.stderr)
        raise


def upsert_sql(table_name, rows):
    """The INSERT for a number of rows, updating the constituency of a postcode that is already there."""
    values = ", ".join(["(%s, %s)"] * rows)
    return (f'INSERT INTO "{table_name}" (postcode, con_code) VALUES {values} '
            'ON CONFLICT (postcode) DO UPDATE SET con_code = EXCLUDED.con_code')


class Loader:
    """Upserts postcode rows in batches, committing each batch."""

    def __init__(self, conn, table_name, batch_size=BATCH_SIZE, max_errors=MAX_ERRORS, err=sys.stderr):
        self.conn = conn
        self.table_name = table_name
        self.batch_size = batch_size
        self.max_errors = max_errors
        self.err = err
        # postcode -> (row number, constituency code). A dict, as one INSERT ... ON CONFLICT can't change a row twice,
        # a later row for the same postcode replaces an earlier one, as it would row by row
        self.batch = {}
        self.loaded = 0
        self.warnings = 0
        self.errors = 0

    def warn(self, row_num, row):
        self.warnings += 1
        if self.warnings <= WARNING_EXAMPLES:
            print(f"Warning: Row {row_num}: Missing postcode or con_code. Skipping. Data: {row}", file=self.err)
            if self.warnings == WARNING_EXAMPLES:
                print("Warning: Further rows missing a postcode or con_code are only counted, see the summary at the end",
                      file=self.err)

    def add(self, row_num, row):
        """Adds a CSV row to the batch, writing the batch when it is full. Returns False after too many errors."""
        postcode = (row.get(CSV_POSTCODE_COL) or "").strip()
        con_code = (row.get(CSV_CON_CODE_COL) or "").strip()
        if not postcode or not con_code:
            self.warn(row_num, row)
            return True
        self.batch[postcode.upper().replace(" ", "")] = (row_num, con_code)
        if len(self.batch) >= self.batch_size:
            return self.flush()
        return True

    def flush(self):
        """Writes and commits the batch. When the database rejects it, writes its rows one at a time, each in a
        savepoint, so only the rows it rejects are skipped. Returns False after too many errors."""
        if not self.batch:
            return True
        rows = list(self.batch.items())
        self.batch = {}
        with self.conn.cursor() as cursor:
            try:
                cursor.execute(upsert_sql(self.table_name, len(rows)),
                               [value for postcode, (_, con_code) in rows for value in (postcode, con_code)])
                self.conn.commit()
                self.loaded += len(rows)
                return True
            except psycopg2.Error:
                self.conn.rollback()
            single = upsert_sql(self.table_name, 1)
            for postcode, (row_num, con_code) in rows:
                cursor.execute("SAVEPOINT con_postcode")
                try:
                    cursor.execute(single, (postcode, con_code))
                    cursor.execute("RELEASE SAVEPOINT con_postcode")
                    self.loaded += 1
                except psycopg2.Error as e:
                    cursor.execute("ROLLBACK TO SAVEPOINT con_postcode")
                    self.errors += 1
                    print(f"DB Error processing row {row_num}: {str(e).strip()}. Postcode: '{postcode}', "
                          f"Con_Code: '{con_code}'. Skipping.", file=self.err)
                    if self.errors > self.max_errors:
                        # Keep the rows written so far
                        self.conn.commit()
                        print(f"Error limit of {self.max_errors} exceeded. Aborting.", file=self.err)
                        return False
            self.conn.commit()
        return True


def load_data_from_csv(conn, table_name, csv_file_path, batch_size=BATCH_SIZE, out=sys.stdout, err=sys.stderr):
    """Loads data from a CSV file into the con-postcodes table. Returns False if it aborted after too many errors."""
    try:
        with open(csv_file_path, 'r', encoding='utf-8', newline='') as file:
            reader = csv.DictReader(file)
            if (reader.fieldnames is None or CSV_POSTCODE_COL not in reader.fieldnames
                    or CSV_CON_CODE_COL not in reader.fieldnames):
                print(f"Error: CSV file '{csv_file_path}' must contain columns '{CSV_POSTCODE_COL}' and "
                      f"'{CSV_CON_CODE_COL}'. Found columns: {reader.fieldnames}", file=err)
                sys.exit(1)

            loader = Loader(conn, table_name, batch_size=batch_size, err=err)
            ok = True
            for row_num, row in enumerate(reader, 1):
                if not loader.add(row_num, row):
                    ok = False
                    break
                if row_num % PROGRESS_EVERY == 0:
                    print(f"Read {row_num} rows, loaded {loader.loaded}, skipped {loader.warnings} without a "
                          f"constituency, {loader.errors} errors", file=out, flush=True)
            if ok:
                ok = loader.flush()
        print(f"Processing {'complete' if ok else 'aborted'} for {csv_file_path}. Inserted/Updated: {loader.loaded}, "
              f"Warnings (skipped rows missing a postcode or con_code): {loader.warnings}, Errors: {loader.errors}",
              file=out, flush=True)
        return ok

    except FileNotFoundError:
        print(f"Error: CSV file not found at {csv_file_path}", file=err)
        sys.exit(1)
    except psycopg2.Error as db_e:  # e.g. the table doesn't exist
        print(f"A PostgreSQL error occurred during data loading: {db_e}", file=err)
        if conn and not conn.closed:
            conn.rollback()
        sys.exit(1)


def main():
    """Main function to load constituency postcode data."""
    parser = argparse.ArgumentParser(description="Load constituency postcode data from CSV.")
    parser.add_argument("--csv-file", required=True, help="Path to the constituency postcodes CSV file.")
    parser.add_argument("--table", default="con-postcodes", help="Name of the target table.")
    parser.add_argument("--batch-size", type=int, default=BATCH_SIZE,
                        help=f"Rows to write and commit at a time, default {BATCH_SIZE}.")
    args = parser.parse_args()
    if args.batch_size < 1:
        parser.error("--batch-size must be at least 1")

    conn = get_db_connection()
    try:
        if not load_data_from_csv(conn, args.table, args.csv_file, batch_size=args.batch_size):
            print("Data loading process aborted due to excessive errors.", file=sys.stderr)
            sys.exit(1)
    except SystemExit:
        raise
    except Exception as e:
        print(f"An unexpected error occurred: {e}", file=sys.stderr)
        sys.exit(1)
    finally:
        conn.close()


if __name__ == "__main__":
    main()
