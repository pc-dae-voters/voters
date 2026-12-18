"""Tests db/load-con-postcodes.py with a stand-in for the database connection: that it commits in batches, keeps the
rows it loaded when the database rejects one, skipping only that row, aborts after too many errors, shows only a few
examples of the rows without a constituency and counts the rest, and merges a postcode repeated in a batch.
Needs psycopg2, not a database. Run by CI, see .github/workflows/ci.yaml
Usage: python3 tests/db/load-con-postcodes-test.py
"""

import importlib.util
import io
import os
import sys
import tempfile
import unittest

import psycopg2

ROOT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
spec = importlib.util.spec_from_file_location("load_con_postcodes",
                                              os.path.join(ROOT_DIR, "db", "load-con-postcodes.py"))
loader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loader)


class FakeConnection:
    """Holds committed rows, and the rows of the open transaction, rejecting the postcodes in bad like a check would."""

    def __init__(self, bad=()):
        self.bad = set(bad)
        self.committed = {}
        self.pending = {}
        self.savepoint = None
        self.commits = 0
        self.closed = False

    def cursor(self):
        return FakeCursor(self)

    def commit(self):
        self.committed.update(self.pending)
        self.pending = {}
        self.commits += 1

    def rollback(self):
        self.pending = {}


class FakeCursor:
    def __init__(self, conn):
        self.conn = conn

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def execute(self, sql, params=None):
        conn = self.conn
        if sql == "SAVEPOINT con_postcode":
            conn.savepoint = dict(conn.pending)
            return
        if sql == "ROLLBACK TO SAVEPOINT con_postcode":
            conn.pending = conn.savepoint
            return
        if sql == "RELEASE SAVEPOINT con_postcode":
            return
        assert sql.startswith('INSERT INTO "con-postcodes"'), sql
        pairs = list(zip(params[0::2], params[1::2]))
        assert sql.count("(%s, %s)") == len(pairs), sql
        postcodes = [postcode for postcode, _ in pairs]
        if len(set(postcodes)) != len(postcodes):
            raise psycopg2.Error("ON CONFLICT DO UPDATE command cannot affect row a second time")
        for postcode, con_code in pairs:
            if postcode in conn.bad:
                # PostgreSQL aborts the whole statement
                raise psycopg2.Error(f"value too long for {postcode}")
        conn.pending.update(pairs)


def write_csv(lines):
    file = tempfile.NamedTemporaryFile("w", suffix=".csv", delete=False, encoding="utf-8")
    file.write("postcode,short_code,__index_level_0__\n")
    file.writelines(line + "\n" for line in lines)
    file.close()
    return file.name


def run(conn, lines, batch_size=3):
    path = write_csv(lines)
    out, err = io.StringIO(), io.StringIO()
    try:
        ok = loader.load_data_from_csv(conn, "con-postcodes", path, batch_size=batch_size, out=out, err=err)
    finally:
        os.unlink(path)
    return ok, out.getvalue(), err.getvalue()


def rows(n, start=0):
    return [f"AB{i} 1AA,C{i % 7},{i}" for i in range(start, start + n)]


class LoadConPostcodesTest(unittest.TestCase):

    def test_commits_every_batch(self):
        conn = FakeConnection()
        ok, out, err = run(conn, rows(7), batch_size=3)
        self.assertTrue(ok)
        self.assertEqual(len(conn.committed), 7)
        self.assertEqual(conn.committed["AB01AA"], "C0")
        self.assertEqual(conn.commits, 3, "two full batches and the rest")
        self.assertIn("Processing complete", out)
        self.assertIn("Inserted/Updated: 7,", out)
        self.assertEqual(err, "")

    def test_a_rejected_row_keeps_the_others(self):
        conn = FakeConnection(bad={"AB41AA"})
        ok, out, err = run(conn, rows(7), batch_size=3)
        self.assertTrue(ok)
        self.assertEqual(sorted(conn.committed), sorted(f"AB{i}1AA" for i in range(7) if i != 4))
        self.assertIn("Inserted/Updated: 6,", out)
        self.assertIn("Errors: 1", out)
        self.assertIn("DB Error processing row 5:", err)
        self.assertIn("Postcode: 'AB41AA'", err)

    def test_too_many_errors_aborts_and_keeps_what_loaded(self):
        conn = FakeConnection(bad={f"AB{i}1AA" for i in range(3, 200)})
        ok, out, err = run(conn, rows(300), batch_size=50)
        self.assertFalse(ok)
        self.assertIn("Error limit of 100 exceeded", err)
        self.assertIn("Processing aborted", out)
        self.assertEqual(sorted(conn.committed), ["AB01AA", "AB11AA", "AB21AA"])

    def test_skipped_rows_show_a_few_examples_then_a_count(self):
        conn = FakeConnection()
        missing = [f"EN77 {i}AA,,{i}" for i in range(25)]
        ok, out, err = run(conn, rows(2) + missing + [",C1,99"])
        self.assertTrue(ok)
        self.assertEqual(err.count("Missing postcode or con_code. Skipping."), loader.WARNING_EXAMPLES)
        self.assertIn("only counted", err)
        self.assertIn("Warnings (skipped rows missing a postcode or con_code): 26,", out)
        self.assertEqual(len(conn.committed), 2)

    def test_a_repeated_postcode_takes_the_last_constituency(self):
        conn = FakeConnection()
        ok, out, err = run(conn, ["ab1 2cd,C1,0", "AB12CD,C2,1", "XY1 1ZZ,C3,2"], batch_size=10)
        self.assertTrue(ok)
        self.assertEqual(conn.committed, {"AB12CD": "C2", "XY11ZZ": "C3"})
        self.assertEqual(err, "")

    def test_missing_columns_fail(self):
        path = write_csv([])
        with open(path, "w", encoding="utf-8") as file:
            file.write("postcode,constituency\nAB1 1AA,C1\n")
        try:
            with self.assertRaises(SystemExit) as e:
                loader.load_data_from_csv(FakeConnection(), "con-postcodes", path, err=io.StringIO())
            self.assertEqual(e.exception.code, 1)
        finally:
            os.unlink(path)


if __name__ == "__main__":
    sys.exit(0 if unittest.main(exit=False).result.wasSuccessful() else 1)
