#!/usr/bin/env python3
"""Auditoría independiente #162: ejecuta scripts/ci/browser.sh SIN real-bridge-contract
en namespace de red solo loopback sobre el SHA exacto 1941f1dc7a8f43106989166f1fcdd32cde0123b7,
verificando por API lookup=false y assist=false.
"""

import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile
import time

SHA = "1941f1dc7a8f43106989166f1fcdd32cde0123b7"


def main() -> int:
    if len(sys.argv) != 2:
        print(f"Uso: {sys.argv[0]} <ruta-a-algora.jar>", file=sys.stderr)
        return 2
    env = {k: os.environ[k] for k in ("PATH", "HOME") if k in os.environ}
    assert not os.getenv("DOCKER_HOST") and not os.getenv("DOCKER_CONTEXT")
    host = sp.check_output(
        ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"],
        env=env,
        text=True,
    ).strip()
    assert host == "unix:///var/run/docker.sock", host

    repo = Path(sp.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
    with tempfile.TemporaryDirectory(prefix="algora-audit162-browser-") as tmp, tempfile.TemporaryDirectory(dir=tmp) as sock:
        root = Path(tmp)
        sp.run(["tar", "-x", "-C", tmp], input=sp.check_output(["git", "archive", SHA], cwd=repo), check=True)
        script = root / "scripts/ci/browser.sh"
        first, marker, _ = script.read_text().partition("# Contrato real Spring Boot")
        assert marker and "real-bridge-contract" not in first
        ready = "generation=$(psql"
        assert first.count(ready) == 1
        script.write_text(
            first.replace(
                ready,
                """curl -q --noproxy '*' -fsS "$RETOLAB_E2E_URL/api/v1/services" |
  jq -e '.judge | select(.lookup == false and .assist == false and .manual == true) | {manual,lookup,assist}'
"""
                + ready,
            )
        )
        (root / "backend/target").mkdir(parents=True)
        shutil.copyfile(sys.argv[1], root / "backend/target/retolab-audit.jar")
        for folder in ("node_modules", "dist"):
            src = repo / "frontend" / folder
            if src.exists():
                shutil.copytree(src, root / "frontend" / folder, symlinks=True)

        cid = sp.check_output(
            [
                "docker", "run", "--rm", "-d", "--network=none",
                "--tmpfs", "/var/lib/postgresql/data",
                "-v", sock + ":/var/run/postgresql",
                "-e", "POSTGRES_USER=algora_ci",
                "-e", "POSTGRES_PASSWORD=ci-only",
                "postgres:17-alpine",
            ],
            env=env,
            text=True,
        ).strip()
        try:
            for _ in range(60):
                if sp.call(["docker", "exec", cid, "pg_isready", "-h", "127.0.0.1", "-U", "algora_ci"],
                           env=env, stdout=sp.DEVNULL) == 0:
                    break
                time.sleep(0.5)
            else:
                raise TimeoutError("PostgreSQL no respondió")
            sp.run(
                [
                    "unshare", "--user", "--map-root-user", "--net", "--pid", "--fork",
                    "--kill-child", "--mount-proc",
                    "bash", "-ec",
                    """
ip link set lo up
socat TCP4-LISTEN:5432,bind=127.0.0.1,reuseaddr,fork UNIX-CONNECT:"$1/.s.PGSQL.5432" &
exec bash scripts/ci/browser.sh
""",
                    "ci", sock,
                ],
                env=env | {"CI": "true", "ALGORA_REQUIRE_BRAVE": "1"},
                cwd=root,
                check=True,
            )
        finally:
            sp.run(["docker", "exec", cid, "sh", "-c", "rm -rf /var/run/postgresql/* /var/run/postgresql/.s.*"],
                   env=env, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
            sp.run(["docker", "rm", "-f", cid], env=env, stdout=sp.DEVNULL, stderr=sp.DEVNULL)
    print("AUDIT162_BROWSER_NO_ASSIST PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
