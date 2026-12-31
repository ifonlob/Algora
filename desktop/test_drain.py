"""Comprobar el drenaje de Desktop con PostgreSQL 17 sin datos ni puertos del usuario."""
import os
from pathlib import Path
import re
import secrets
import subprocess
import time
import unittest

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
