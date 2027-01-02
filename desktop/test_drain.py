"""Comprobar el drenaje de Desktop con PostgreSQL 17 sin datos ni puertos del usuario."""
import os
from pathlib import Path
import re
import secrets
import select
import subprocess
import time
import unittest
from unittest.mock import patch

import algora


@unittest.skipUnless(os.getenv("ALGORA_TEST_DRAIN_PG") == "1", "Requiere Docker y PostgreSQL 17 local")
class DrainTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        compose = (Path(__file__).resolve().parents[1] / "compose.yaml").read_text()
        image = re.search(r"image: (postgres:17-alpine@sha256:[0-9a-f]{64})\n", compose)[1]
        cls.cid = subprocess.check_output([
            "docker", "run", "--pull=never", "-d", "--rm", "--network", "none",
            "--tmpfs", "/var/lib/postgresql/data:size=256m", "-e", "POSTGRES_PASSWORD", image,
        ], env=dict(os.environ, POSTGRES_PASSWORD=secrets.token_hex(32)), text=True).strip()
        if not re.fullmatch("[0-9a-f]{64}", cls.cid):
            raise RuntimeError("Identidad del contenedor no válida")
        cls.addClassCleanup(subprocess.run, ["docker", "stop", cls.cid], check=True, stdout=subprocess.DEVNULL)
        deadline = time.monotonic() + 45
        while subprocess.run(["docker", "exec", cls.cid, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
                             stdout=subprocess.DEVNULL).returncode:
            if time.monotonic() >= deadline:
                raise TimeoutError("PostgreSQL no disponible")
            time.sleep(.2)
        cls.d = object.__new__(algora.Desktop)
        cls.d.db = "postgres"
        cls.d.postgres = lambda *args, **kw: subprocess.run(
            ["docker", "exec", "-i", "-e", "PGUSER=postgres", cls.cid, *args], check=True, **kw)
        cls.d.sql("postgres", """
            CREATE TABLE execution(state text);
            CREATE TABLE import_job(state text);
            CREATE TABLE tutoring(state text);
            CREATE TABLE judge_intent(state text DEFAULT 'CANDIDATE', channel text DEFAULT 'BRIDGE',
                observed_phase text DEFAULT 'PAGE_VERDICT_PENDING', remote_verdict_raw text DEFAULT 'IQ',
                remote_verdict text, observed_remote_id text DEFAULT '123', lease_owner text, lease_until timestamptz,
                claimed_at timestamptz DEFAULT now() - interval '20 minutes',
                expires_at timestamptz DEFAULT now() - interval '6 minutes');
        """)

    def setUp(self):
        self.d.sql("postgres", "TRUNCATE judge_intent; INSERT INTO judge_intent DEFAULT VALUES;")

    def test_expired_passive_observation_preserves_history_and_allows_close(self):
        snapshot = "SELECT to_jsonb(i) FROM judge_intent i"
        before = self.d.sql("postgres", snapshot)
        self.assertFalse(self.d.busy())
        self.assertEqual(self.d.sql("postgres", snapshot), before)

    def test_other_or_ambiguous_work_still_blocks(self):
        for change in (
            "expires_at=now()-interval '4 minutes'", "expires_at=now()+interval '1 minute'",
            "state='CLAIMED'", "state='PREPARED'", "state='POLLING'", "channel='D_PLUS'",
            "observed_phase=NULL", "observed_phase='SUBMISSION_PAGE'", "remote_verdict_raw=NULL",
            "remote_verdict='AC'", "observed_remote_id=NULL", "claimed_at=NULL",
            "lease_owner='worker'", "lease_until=now()+interval '1 minute'",
        ):
            with self.subTest(change=change):
                self.d.sql("postgres", "TRUNCATE judge_intent; INSERT INTO judge_intent DEFAULT VALUES;"
                           f"UPDATE judge_intent SET {change}; INSERT INTO judge_intent DEFAULT VALUES;")
                self.assertTrue(self.d.busy())

    def test_promoted_iq_and_terminal_observation(self):
        self.d.sql("postgres", "UPDATE judge_intent SET state='OBSERVED', expires_at=now()")
        self.assertTrue(self.d.busy())
        self.d.sql("postgres", "UPDATE judge_intent SET expires_at=now()-interval '6 minutes'")
        self.assertFalse(self.d.busy())
        self.d.sql("postgres", """UPDATE judge_intent SET expires_at=now(), remote_verdict='AC',
                  remote_verdict_raw='AC', observed_phase='PAGE_VERDICT_OBSERVED'""")
        self.assertFalse(self.d.busy())

    def test_inclusive_deadline(self):
        self.d.sql("postgres", """ALTER TABLE judge_intent RENAME TO original;
            CREATE VIEW judge_intent AS SELECT state, channel, observed_phase, remote_verdict_raw,
            remote_verdict, observed_remote_id, lease_owner, lease_until, claimed_at,
            statement_timestamp()-interval '5 minutes' AS expires_at FROM original""")
        try:
            self.assertTrue(self.d.busy())
        finally:
            self.d.sql("postgres", "DROP VIEW judge_intent; ALTER TABLE original RENAME TO judge_intent")

    def test_concurrent_transaction_before_final_check(self):
        sql = self.d.sql
        with subprocess.Popen(["docker", "exec", "-i", self.cid, "psql", "-XqAt", "-U", "postgres",
                               "-v", "ON_ERROR_STOP=1"], stdin=subprocess.PIPE, stdout=subprocess.PIPE) as pg:
            def start_transaction(db, query):
                result = sql(db, query)
                if "to_regclass" in query:
                    pg.stdin.write(b"BEGIN; SELECT 'ready' FROM judge_intent FOR UPDATE;\n")
                    pg.stdin.flush()
                    self.assertTrue(select.select([pg.stdout], [], [], 10)[0])
                    self.assertEqual(pg.stdout.readline(), b"ready\n")
                return result

            try:
                with patch.object(self.d, "sql", side_effect=start_transaction):
                    self.assertTrue(self.d.busy())
            finally:
                pg.communicate(b"ROLLBACK;\n", timeout=10)
        self.assertEqual(pg.returncode, 0)
        self.assertFalse(self.d.busy())
