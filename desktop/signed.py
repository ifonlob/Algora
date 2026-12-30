"""Dos builds locales; firma auténtica efímera, metadatos de GitHub simulados."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import tarfile
import tempfile
from unittest.mock import patch

import algora


def signed_update(d, package):
    v = package.name.removeprefix("algora-").removesuffix(".tar.gz")
    algora.version(v)
    with tarfile.open(package) as archive:
        line = archive.extractfile(f"algora-{v}/CHANGELOG.md").read(150)
        sha = re.search(rb"Revisi.*?: ([a-f0-9]{40})\.", line)[1].decode()
    data = package.read_bytes()
    digest = hashlib.sha256(data).hexdigest()
    key = d.tmp / "ephemeral"
    other = d.tmp / "other"
    for path in (key, other):
        sp.run(["openssl", "genpkey", "-algorithm", "Ed25519", "-out", path], check=True)
    sp.run(["openssl", "pkey", "-in", key, "-pubout", "-out", d.config / "release.pub"], check=True)
    pub = d.config/"release.pub"
    d.trust("pin", algora.public_key(pub)[1], pub, v, digest)
    run = dict(id=14, path=".github/workflows/release.yml", event="push", head_branch="v"+v,
               head_sha=sha, status="completed", conclusion="success", repository=dict(full_name=algora.REPO))
    release = dict(tag_name="v"+v, draft=False, prerelease=False,
                   assets=[dict(name=package.name, digest="sha256:" + digest),
                           dict(name="desktop-kit.tgz", digest="sha256:" + "c"*64)])
    manifest = dict(certified=True, version=v, repository=algora.REPO, commit=sha, run=14,
                    desktop_protocol=1, platform="linux-x86_64", sha256=digest, report_sha256="b"*64,
                    kit_sha256="c"*64, artifact_sha256="d"*64)

    def attempt(signer=key, change=None, ci=run, corrupt=False, bad_sig=False):
        doc = d.tmp / "manifest"
        doc.write_text(json.dumps({**manifest, **(change or {})}))
        signature = sp.check_output(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", signer, "-in", doc])
        artifact = dict(name="algora-distribucion", workflow_run=run, digest="sha256:"+"d"*64)
        responses = [json.dumps(release), doc.read_bytes(), signature[::-1] if bad_sig else signature,
                     json.dumps(ci), json.dumps(dict(total_count=1, artifacts=[artifact])),
                     data+b"!" if corrupt else data]
        with patch("algora.fetch", side_effect=responses):
            return d.action("update")

    before = d.committed.read_bytes()
    for case in (dict(signer=other), dict(bad_sig=True), dict(corrupt=True),
                 dict(ci=dict(run, conclusion="failure")), dict(ci=dict(run, head_sha="0"*40)),
                 dict(change={"desktop_protocol": 2}), dict(change={"platform": "other"}),
                 dict(change={"version": "0.0.1"}), dict(change={"certified": False}),
                 dict(change={"artifact_sha256": ""}), dict(change={"artifact_sha256": "e"*64}),
                 dict(change={"desktop_protocol": True}), dict(change={"kit_sha256": "d"*64})):
        try:
            attempt(**case)
        except (RuntimeError, sp.CalledProcessError):
            assert d.committed.read_bytes() == before
        else:
            raise AssertionError("El canal aceptó un candidato inválido")
    print("13 rechazos, selector original intacto", flush=True)
    print(attempt(), flush=True)
    assert d.selected()["digest"] == digest


def verify(d, initial, package):
    original = hashlib.sha256(initial.read_bytes()).hexdigest()
    d.install([initial, original])
    d.select_release(d.selected())
    jar = d.root / "backend/algora.jar"
    initial_binary = hashlib.sha256(jar.read_bytes()).digest()
    jar.write_bytes(b"corrupt")
    d.current.write_text("{")
    d.action("repair")
    assert hashlib.sha256(jar.read_bytes()).digest() == initial_binary
    try:
        with d.database(), d.server():
            assert d.sql(d.db, "select count(*) from import_job") == "0"
        signed_update(d, package)
        assert hashlib.sha256((d.root / "backend/algora.jar").read_bytes()).digest() != initial_binary
        with d.database():
            d.sql(d.db, """insert into revision(problem_id,code,name,kind)
                  select min(id),'// after','after','MANUAL' from problem""")
        d.action("rollback")
        assert d.selected()["digest"] == original
        fresh = algora.Desktop()
        fresh.action("repair")
        assert fresh.selected()["highest"] == package.name[7:-7]
        algora.write(fresh.config/"automatic", b"1")
        with patch.object(fresh, "check") as check:
            fresh.periodic()
            check.assert_not_called()
        fresh.action("auto")
        assert not fresh.selected().get("paused_after_rollback")
        with d.database():
            assert d.sql(d.db, "select count(*) from revision where code='// after'") == "1"
        print("Reparación, actualización y retorno entre dos JAR V23 diferentes; revisión posterior conservada")
    finally:
        d.compose("down", "-v")


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Se requieren aserciones")
    os.umask(0o077)
    initial, package, jdk = [Path(p).resolve() for p in sys.argv[1:]]
    with tempfile.TemporaryDirectory() as home, tempfile.TemporaryDirectory(dir=os.environ["XDG_RUNTIME_DIR"]) as runtime:
        algora.Desktop.runtime_name = Path(runtime).name
        env = dict(HOME=home, PATH="/usr/bin:/bin", XDG_RUNTIME_DIR=os.environ["XDG_RUNTIME_DIR"],
                   DBUS_SESSION_BUS_ADDRESS=os.environ["DBUS_SESSION_BUS_ADDRESS"])
        with patch.dict(os.environ, env, clear=True):
            d = algora.Desktop()
            d.env.update(RETOLAB_API_PORT="29781", RETOLAB_WEB_PORT="29781", RETOLAB_RUNNER_PORT="29782",
                         RETOLAB_DB_PORT="59481", RETOLAB_SANDBOX_JDK=str(jdk))
            verify(d, initial, package)
