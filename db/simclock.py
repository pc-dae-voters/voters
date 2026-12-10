"""The virtual date, from the database's sim_today(), see db/sim-clock.sql, for the loaders to use instead of the real
date. Falls back to the real date if the database has no virtual clock yet."""

from datetime import date


def sim_today(conn):
    """The virtual date, or today's date if the database has no sim_today() function."""
    try:
        with conn.cursor() as cursor:
            cursor.execute("SELECT to_regprocedure('sim_today()') IS NOT NULL")
            if cursor.fetchone()[0]:
                cursor.execute("SELECT sim_today()")
                return cursor.fetchone()[0]
    except Exception:
        conn.rollback()
    return date.today()
