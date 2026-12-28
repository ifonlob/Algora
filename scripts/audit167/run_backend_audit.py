#!/usr/bin/env python3
"""Ejecuta Independent167Test sobre copia limpia de git archive del SHA exacto #167
y verifica el bytecode compilado de Importer.fetch (handler SourceLimit antes de IOException).
"""

from __future__ import annotations

import os
import shutil
import subprocess as sp
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

SHA = "6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3"


def main() -> int:
    repo = Path(sp.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
    env = {k: os.environ[k] for k in ("PATH", "HOME", "DOCKER_HOST", "TESTCONTAINERS_RYUK_DISABLED") if k in os.environ}

    with tempfile.TemporaryDirectory(prefix="algora-audit167-backend-") as d:
        root = Path(d)
        archive = sp.check_output(["git", "archive", SHA, "backend"], cwd=repo)
        sp.run(["tar", "-x", "-C", str(root)], input=archive, check=True)
        backend = root / "backend"
        shutil.copy(Path(__file__).with_name("Independent167Test.java"), backend / "src/test/java/es/retolab")

        tests = "Independent167Test,ImporterSourceLimitTest,OfficialCloseConcurrencyTest,RestorationTest,HybridShadowTest"
        proc = sp.run(
            ["./mvnw", "-B", "-ntp", f"-Dtest={tests}", "test"],
            cwd=backend,
            env=env,
            stdout=sp.PIPE,
            stderr=sp.STDOUT,
            text=True,
        )
        for line in proc.stdout.splitlines():
            if line.startswith("AUDIT167_"):
                print(line, flush=True)

        total_tests = 0
        total_failures = []
        for cls in tests.split(","):
            report = backend / f"target/surefire-reports/TEST-es.retolab.{cls}.xml"
            if not report.exists():
                print(proc.stdout[-3000:], file=sys.stderr)
                return 1
            suite = ET.parse(report).getroot()
            t = int(suite.get("tests", "0"))
            total_tests += t
            fails = [
                f"{cls}#{tc.get('name')}"
                for tc in suite.findall("testcase")
                if tc.find("failure") is not None or tc.find("error") is not None
            ]
            total_failures.extend(fails)
            print(
                f"AUDIT167_SUITE {cls} tests={t} failures={suite.get('failures')} "
                f"errors={suite.get('errors')} skipped={suite.get('skipped')}",
                flush=True,
            )
        if proc.returncode != 0 or total_failures:
            print("FAILED:", total_failures, file=sys.stderr)
            print(proc.stdout[-3000:], file=sys.stderr)
            return 1

        # Verificación forense de bytecode de Importer.fetch
        javap_imp = sp.check_output(
            ["javap", "-c", "-p", str(backend / "target/classes/es/retolab/Importer.class")],
            text=True,
        )
        in_fetch = False
        fetch_lines = []
        for line in javap_imp.splitlines():
            if "es.retolab.Importer$Download fetch(" in line:
                in_fetch = True
            elif in_fetch and line.strip() == "":
                break
            if in_fetch:
                fetch_lines.append(line)
        fetch_text = "\n".join(fetch_lines)
        exc_table = fetch_text.split("Exception table:")[-1]
        sl_pos = exc_table.find("Class es/retolab/Importer$SourceLimit")
        io_pos = exc_table.find("Class java/io/IOException")
        sl_before_io = sl_pos != -1 and io_pos != -1 and sl_pos < io_pos
        print(
            f"AUDIT167_IMPORTER_BYTECODE sourceLimitHandlerBeforeIOException={sl_before_io} "
            f"totalTests={total_tests}",
            flush=True,
        )
        for line in exc_table.splitlines():
            if any(tok in line for tok in ("from", "SourceLimit", "IOException", "any")):
                print("  EXC_TABLE:", line.strip(), flush=True)
        if not sl_before_io:
            return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
