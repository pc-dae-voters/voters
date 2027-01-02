"""Tests db/load-test-people.py's users with a stand-in for the database cursor: that it marks the test people's users
as real people's, users.real_person, gives the chat, national READ in the chat scope, only to the people whose entry
says "chat": true, takes it away from the others, admins included, and keeps their other roles.
Needs psycopg2, not a database. Run by CI, see .github/workflows/ci.yaml
Usage: python3 tests/db/load-test-people-test.py
"""

import contextlib
import importlib.util
import io
import os
import unittest

ROOT_DIR = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
spec = importlib.util.spec_from_file_location("load_test_people", os.path.join(ROOT_DIR, "db", "load-test-people.py"))
loader = importlib.util.module_from_spec(spec)
spec.loader.exec_module(loader)

CHAT_READ = {"national": "READ"}


class FakeCursor:
    """Answers the loader's queries about roles, scopes and users, and records its changes to users."""

    def __init__(self, user=None, chat_scope=True):
        self.user = user  # (id, username, context) of the citizen's existing user
        self.scopes = ["voters", "users", "chat"] if chat_scope else ["voters", "users"]
        self.changes = []
        self.result = []

    def execute(self, sql, params=None):
        sql = " ".join(sql.split())
        if sql.startswith("SELECT name FROM roles"):
            self.result = [("READ",), ("ADMIN",)]
        elif sql.startswith("SELECT name FROM scopes"):
            self.result = [(s,) for s in self.scopes]
        elif sql.startswith("SELECT 1 FROM scopes WHERE name"):
            self.result = [(1,)] if params[0] in self.scopes else []
        elif sql.startswith("SELECT id, username, context FROM users"):
            self.result = [self.user] if self.user else []
        elif sql.startswith(("UPDATE users", "INSERT INTO users")):
            self.changes.append((sql, params))
        else:
            raise AssertionError(f"unexpected SQL {sql}")

    def fetchone(self):
        return self.result[0] if self.result else None

    def fetchall(self):
        return self.result


def json_of(value):
    """The dict a psycopg2 Json adapter wraps."""
    return value.adapted


class AddUserTest(unittest.TestCase):

    def add(self, person, user=None, chat_scope=True):
        cursor = FakeCursor(user, chat_scope)
        with contextlib.redirect_stderr(io.StringIO()) as err:
            added = loader.add_user(cursor, 42, {"key": "p", **person}, 4, loader.chat_scope_exists(cursor))
        return cursor, added, err.getvalue()

    def inserted_context(self, cursor):
        sql, params = next(c for c in cursor.changes if c[0].startswith("INSERT"))
        self.assertIn("real_person", sql)
        self.assertTrue(sql.endswith("%s, TRUE)"), sql)
        return json_of(params[4])

    def updated_context(self, cursor):
        updates = [c for c in cursor.changes if c[0].startswith("UPDATE users SET context")]
        return json_of(updates[0][1][0]) if updates else None

    def test_a_new_user_is_a_real_person_without_the_chat(self):
        cursor, added, _ = self.add({"username": "paula.carlton"})
        self.assertTrue(added)
        self.assertEqual(self.inserted_context(cursor), {})

    def test_a_new_user_whose_entry_says_chat_gets_it(self):
        cursor, _, _ = self.add({"username": "olivia.carlton", "chat": True})
        self.assertEqual(self.inserted_context(cursor), {"scopes": {"chat": CHAT_READ}})

    def test_an_admin_gets_every_role_but_not_the_chat_by_default(self):
        cursor, _, _ = self.add({"admin": True})
        self.assertEqual(self.inserted_context(cursor), {"scopes": {
            "voters": {"national": ["READ", "ADMIN"]}, "users": {"national": ["READ", "ADMIN"]}}})

    def test_an_admin_whose_entry_says_chat_gets_it(self):
        cursor, _, _ = self.add({"admin": True, "chat": True})
        self.assertEqual(self.inserted_context(cursor)["scopes"]["chat"], CHAT_READ)

    def test_the_chat_is_taken_away_when_the_entry_no_longer_says_so_and_other_roles_are_kept(self):
        current = {"scopes": {"voters": {"national": "READ"}, "chat": CHAT_READ}}
        cursor, added, _ = self.add({"username": "paula.carlton"}, (7, "paula.carlton", current))
        self.assertFalse(added)
        self.assertEqual(self.updated_context(cursor), {"scopes": {"voters": {"national": "READ"}}})
        self.assertIn(("UPDATE users SET real_person = TRUE WHERE id = %s AND NOT real_person", (7,)), cursor.changes)

    def test_an_existing_user_whose_entry_says_chat_gets_it(self):
        cursor, _, _ = self.add({"username": "paul.carlton", "chat": True}, (7, "paul.carlton", {}))
        self.assertEqual(self.updated_context(cursor), {"scopes": {"chat": CHAT_READ}})

    def test_the_scopes_as_a_list_are_merged(self):
        current = {"scopes": [{"voters": {"national": "READ"}}, {"chat": CHAT_READ}]}
        cursor, _, _ = self.add({}, (7, "42", current))
        self.assertEqual(self.updated_context(cursor), {"scopes": {"voters": {"national": "READ"}}})

    def test_an_unchanged_context_is_left_alone(self):
        cursor, _, _ = self.add({"chat": True}, (7, "42", {"scopes": {"chat": CHAT_READ}}))
        self.assertIsNone(self.updated_context(cursor))
        self.assertEqual(len(cursor.changes), 1)  # only the real_person mark

    def test_without_the_chat_scope_it_warns_and_gives_no_chat(self):
        cursor, _, err = self.add({"chat": True}, chat_scope=False)
        self.assertEqual(self.inserted_context(cursor), {})
        self.assertIn("no chat scope", err)

    def test_chat_must_be_true_or_false(self):
        with self.assertRaises(ValueError):
            self.add({"chat": "yes"})


if __name__ == "__main__":
    unittest.main()
