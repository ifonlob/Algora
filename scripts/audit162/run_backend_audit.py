#!/usr/bin/env python3
"""Ejecuta Independent162Test sobre una copia limpia de git archive del SHA auditado #162
y realiza la verificación forense de bytecode de Importer.fetch (SourceLimit vs catch IOException).
"""

from __future__ import annotations

import os
import shutil
import subprocess as sp
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

SHA = "1941f1dc7a8f43106989166f1fcdd32cde0123b7"


def main() -> int:
    repo = Path(sp.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
    env = {k: os.environ[k] for k in ("PATH", "HOME", "DOCKER_HOST", "TESTCONTAINERS_RYUK_DISABLED") if k in os.environ}

    with tempfile.TemporaryDirectory(prefix="algora-audit162-backend-") as d:
        root = Path(d)
        archive = sp.check_output(["git", "archive", SHA, "backend"], cwd=repo)
        sp.run(["tar", "-x", "-C", str(root)], input=archive, check=True)
        backend = root / "backend"
        shutil.copy(Path(__file__).with_name("Independent162Test.java"), backend / "src/test/java/es/retolab")

        proc = sp.run(
            ["./mvnw", "-B", "-ntp", "-Dtest=Independent162Test", "test"],
            cwd=backend,
            env=env,
            stdout=sp.PIPE,
            stderr=sp.STDOUT,
            text=True,
        )
        for line in proc.stdout.splitlines():
            if line.startswith("AUDIT162 "):
                print(line, flush=True)
        report = backend / "target/surefire-reports/TEST-es.retolab.Independent162Test.xml"
        if not report.exists():
            print(proc.stdout[-3000:], file=sys.stderr)
            return 1
        suite = ET.parse(report).getroot()
        failures = [t.get("name") for t in suite.findall("testcase") if t.find("failure") is not None or t.find("error") is not None]
        print(
            f"AUDIT162_BACKEND tests={suite.get('tests')} failures={suite.get('failures')} "
            f"errors={suite.get('errors')} skipped={suite.get('skipped')} failed={failures}",
            flush=True,
        )
        if proc.returncode != 0 or failures:
            print(proc.stdout[-3000:], file=sys.stderr)
            return 1

        # Verificación forense de bytecode de Importer.fetch y Importer$SourceLimit
        javap_sl = sp.check_output(
            ["javap", "-p", str(backend / "target/classes/es/retolab/Importer$SourceLimit.class")],
            text=True,
        )
        javap_imp = sp.check_output(
            ["javap", "-c", "-p", str(backend / "target/classes/es/retolab/Importer.class")],
            text=True,
        )
        extends_io = "extends java.io.IOException" in javap_sl
        in_fetch = False
        fetch_lines = []
        for line in javap_imp.splitlines():
            if "private es.retolab.Importer$Download fetch(" in line:
                in_fetch = True
            elif in_fetch and line.strip() == "":
                break
            if in_fetch:
                fetch_lines.append(line)
        fetch_text = "\n".join(fetch_lines)
        throws_sl_inside_io_catch = (
            "class es/retolab/Importer$SourceLimit" in fetch_text
            and "Class java/io/IOException" in fetch_text
            and "Class es/retolab/Importer$SourceLimit" not in fetch_text.split("Exception table:")[-1]
        )
        print(
            f"AUDIT162_IMPORTER_FORENSIC sourceLimitExtendsIOException={extends_io} "
            f"swallowedByCatchIOException={throws_sl_inside_io_catch}",
            flush=True,
        )
        for line in fetch_lines:
            if any(tok in line for tok in ("SourceLimit", "Exception table:", "from    to", "Class java/io/IOException", "recordScopeStop", "finish")):
                print("  BYTECODE:", line.strip(), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
