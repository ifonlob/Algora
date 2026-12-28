#!/usr/bin/env python3
"""Auditoría independiente de los 8 mutantes del candidato #162 MÁS 7 sub-mutantes finos de M7 (M7a..M7g).

Distingue:
- detectar la eliminación de TODA la fase 2 (M7 en verify-mutants.py)
de
- demostrar la necesidad individual de cada defensa concreta (second ownership.find,
  lockedGen, lockedProfile, lockedScope, lockedIntent, pollExpiresAt y admitBeforeTransport en JudgePoller).
"""

from __future__ import annotations

import os
import subprocess as sp
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

SHA = "1941f1dc7a8f43106989166f1fcdd32cde0123b7"

SUB_MUTANTS_M7 = [
    (
        "M7a-second-ownership-find-only",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "return expected.equals(second) ? Optional.of(expected.language()) : Optional.empty();",
        "return Optional.of(expected.language());",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
    (
        "M7b-phase2-lockedGen-only",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "if (!expected.generation().equals(lockedGen)) return Optional.empty();",
        "if (false && !expected.generation().equals(lockedGen)) return Optional.empty();",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
    (
        "M7c-phase2-lockedProfile-only",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (lockedProfile == null || !lockedProfile.lookupEnabled()
                    || !lockedProfile.judge().equals(expected.judge())
                    || lockedProfile.epoch() != expected.profileEpoch()
                    || !lockedProfile.accountId().equals(expected.accountId())) {
                return Optional.empty();
            }""",
        """            if (false && lockedProfile == null) {
                return Optional.empty();
            }""",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
    (
        "M7d-phase2-lockedScope-only",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (lockedScope != null && lockedScope.stopped()
                    && (lockedScope.blockedUntil() == null || now.isBefore(lockedScope.blockedUntil()))) {
                return Optional.empty();
            }""",
        """            if (false && lockedScope != null) {
                return Optional.empty();
            }""",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
    (
        "M7e-phase2-lockedIntent-only",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (lockedIntent == null
                    || !expected.generation().equals(lockedIntent.generation())
                    || !expected.judge().equals(lockedIntent.judge())
                    || !expected.accountId().equals(lockedIntent.expectedAccount())
                    || expected.problemId() != lockedIntent.problemId()
                    || expected.language() != lockedIntent.language()) {
                return Optional.empty();
            }""",
        """            if (false && lockedIntent == null) {
                return Optional.empty();
            }""",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
    (
        "M7f-phase2-pollExpiresAt-only",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (checkExpiryAt != null && lockedIntent.pollExpiresAt() != null
                    && !checkExpiryAt.isBefore(lockedIntent.pollExpiresAt().toInstant())) {
                return Optional.empty();
            }""",
        """            if (false && checkExpiryAt != null && lockedIntent != null) {
                return Optional.empty();
            }""",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
    (
        "M7g-poller-pre-transport-admitBeforeTransport",
        "backend/src/main/java/es/retolab/JudgePoller.java",
        "Language expectedLanguage = store.admitBeforeTransport(task, clock.instant()).orElse(null);",
        "Language expectedLanguage = Language.JAVA;",
        "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest",
    ),
]


def run_suite(backend: Path, tests: str, env: dict[str, str]) -> tuple[int, list[str]]:
    proc = sp.run(
        ["./mvnw", "-B", "-ntp", f"-Dtest={tests}", "test"],
        cwd=backend,
        env=env,
        stdout=sp.PIPE,
        stderr=sp.STDOUT,
        text=True,
    )
    failed = []
    for cls in tests.split(","):
        report = backend / "target/surefire-reports" / f"TEST-es.retolab.{cls}.xml"
        if report.exists():
            root = ET.parse(report).getroot()
            for tc in root.findall("testcase"):
                if tc.find("failure") is not None or tc.find("error") is not None:
                    failed.append(f"{cls}#{tc.get('name')}")
    return proc.returncode, failed


def main() -> int:
    repo = Path(sp.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip())
    env = {k: os.environ[k] for k in ("PATH", "HOME", "DOCKER_HOST", "TESTCONTAINERS_RYUK_DISABLED") if k in os.environ}

    # 1. Repetir los 8 mutantes oficiales del candidato #162
    print("=== 1/2: Ejecutando verify-mutants.py oficial sobre", SHA, "===", flush=True)
    off = sp.run(
        ["python3", "-Bu", "scripts/cert/verify-mutants.py", "--ref", SHA],
        cwd=repo,
        env=env,
        stdout=sp.PIPE,
        stderr=sp.STDOUT,
        text=True,
    )
    print(off.stdout, flush=True)
    if off.returncode != 0:
        return off.returncode

    # 2. Evaluar los 7 sub-mutantes finos de M7 contra las pruebas existentes del candidato
    print("=== 2/2: Sub-mutantes finos M7a..M7g sobre", SHA, "===", flush=True)
    with tempfile.TemporaryDirectory(prefix="algora-m7-audit-") as d:
        root = Path(d)
        archive = sp.check_output(["git", "archive", SHA, "backend"], cwd=repo)
        sp.run(["tar", "-x", "-C", str(root)], input=archive, check=True)
        backend = root / "backend"
        rc_base, failed_base = run_suite(backend, "JudgeAuditRegressionTest,JudgePollerTest,JudgeSubmissionsTest", env)
        if rc_base != 0 or failed_base:
            print("ERROR baseline:", rc_base, failed_base, file=sys.stderr)
            return 1

        detected = 0
        survived = []
        for name, rel, old, new, tests in SUB_MUTANTS_M7:
            path = root / rel
            orig = path.read_text(encoding="utf-8")
            assert orig.count(old) == 1, f"{name}: count={orig.count(old)}"
            try:
                path.write_text(orig.replace(old, new, 1), encoding="utf-8")
                rc, failed = run_suite(backend, tests, env)
                if rc != 0 or failed:
                    detected += 1
                    print(f"SUBMUTANT_DETECTED {name} -> {failed}", flush=True)
                else:
                    survived.append(name)
                    print(f"SUBMUTANT_SURVIVED {name} (suite pasó intacta)", flush=True)
            finally:
                path.write_text(orig, encoding="utf-8")

        print(f"SUBMUTANT_SUMMARY detected={detected}/{len(SUB_MUTANTS_M7)} survived={survived}", flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
