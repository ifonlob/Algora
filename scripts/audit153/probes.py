"""Desde raíz. El rojo de titularidad queda visible; los mutantes deben fallar en su aserción."""
import os
from pathlib import Path
import shutil
import sys
import subprocess as sp
import tempfile
import xml.etree.ElementTree as ET

sha = "23dc7fd3027b626b41e803b19959740accad7d86"
env = {k: os.environ[k] for k in ("PATH","HOME")}
cases = [
    ("JudgeRequestQuota","b.used < 8","b.used < 7","simultaneousBudgetAndBoundary"),
    ("JudgeRequestQuota","at.plusMinutes(5)","at.plusMinutes(6)","simultaneousBudgetAndBoundary"),
    ("JudgeBridgeSecurity","now.isBefore(pendingPairing.expiresAt()) ?","now.isBefore(pendingPairing.expiresAt().plusSeconds(1)) ?","oldPairReplacementExpiryAndRevocation"),
    ("JudgeSubmissions","effectiveNow.isBefore(row.blockedUntil())","effectiveNow.isBefore(row.blockedUntil().minusSeconds(1))","scopeAndCatalogueAreDistinct"),
]
with tempfile.TemporaryDirectory() as d:
    sp.run(["tar","-x","-C",d],input=sp.check_output(["git","archive",sha,"backend"]),check=True)
    root=Path(d)/"backend"
    shutil.copy(Path(__file__).with_name("Independent153Test.java"),root/"src/test/java/es/retolab")
    report=root/"target/surefire-reports/TEST-es.retolab.Independent153Test.xml"
    def run(method=""):
        report.unlink(missing_ok=True)
        p=sp.run(["./mvnw","-B","-ntp","-Dtest=Independent153Test"+("#"+method if method else ""),"test"],
                 cwd=root,env=env,stdout=sp.PIPE,stderr=sp.STDOUT,text=True)
        if not report.exists():
            print(p.stdout[-3000:])
            raise RuntimeError("Sin informe")
        for line in p.stdout.splitlines():
            if line.startswith("AUDIT "): print(line,flush=True)
        suite=ET.parse(report).getroot()
        assert suite.get("errors")=="0" and suite.get("skipped")=="0",p.stdout[-3000:]
        failures=[t.get("name") for t in suite.findall("testcase") if t.find("failure") is not None]
        print(method or "baseline",suite.get("tests"),"failures",failures,flush=True)
        assert bool(failures)==bool(p.returncode)
        return failures
    baseline=run()
    for name,a,b,target in ([] if "--baseline" in sys.argv else cases):
        file=root/f"src/main/java/es/retolab/{name}.java"
        original=file.read_text()
        assert a in original
        file.write_text(original.replace(a,b,1))
        assert run(target)==[target],a
        file.write_text(original)
        print("DETECTED",name,a,"=>",b,flush=True)
    if baseline:
        raise SystemExit("Incidencias en el candidato: "+str(baseline))
