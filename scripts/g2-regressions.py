"""Reproduce #144 y #145 con PostgreSQL 17 desechable y muestras sintéticas."""
import json
from pathlib import Path
import subprocess
import tempfile

import g2


def partition(database, suites, directory):
    state_file = directory / "state.json"
    state = g2.start(database, state_file)
    try:
        url = f"http://127.0.0.1:{state['web']}"
        sql = ["docker", "exec", "-i", state["name"], "psql", "-X", "-U", "g2", "-d", database,
               "-v", "ON_ERROR_STOP=1"]
        generation = g2.output(*sql, "-Atc", "SELECT generation FROM workspace")
        if not generation or json.loads(g2.fetch(url + "/api/v1/workspace"))["generation"] != generation:
            raise RuntimeError("El proxy no apunta a la base desechable")
        subprocess.run(sql, input=Path("scripts/ci/editor-samples.sql").read_bytes(), env=g2.ENV, check=True)
        for tests in suites:
            g2.run("./node_modules/.bin/playwright", "test", "--workers=1", "--forbid-only", "--retries=0",
                   "--output", directory / "results", *tests, cwd=g2.ROOT / "frontend",
                   env=g2.ENV | {"RETOLAB_E2E_URL": url, "ALGORA_E2E_GENERATION": generation})
    finally:
        g2.stop(state_file)


if __name__ == "__main__":
    if (g2.ROOT / ".env").exists() or list((g2.ROOT / "frontend").glob(".env*")):
        raise SystemExit("Se requiere worktree sin .env.")
    with tempfile.TemporaryDirectory(dir=g2.LAB) as tmp:
        directory = Path(tmp)
        g2.run("./node_modules/.bin/vite", "build", "--outDir", directory / "dist", cwd=g2.ROOT / "frontend")
        partition("editor_resume", [
            ["tests/flujo-real.spec.ts", "--grep", "sesión abandonada"],
            ["tests/astra-regressions.spec.ts", "tests/confirm-ac.spec.ts", "tests/practice-flow.spec.ts"],
        ], directory)
        partition("editor_flow", [["tests/flujo-real.spec.ts"]], directory)
