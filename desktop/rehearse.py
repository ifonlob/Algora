"""Ensayo de primera instalación con ZIP real de Actions y firma efímera.

Solo usa un HOME temporal. No crea una entrega, un acta ni una raíz oficial.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import tarfile
import tempfile
from unittest.mock import patch
import zipfile

import algora
from certification import provenance
from verify_kit import verify


def main(args, home):
    algora.version(args.version)
    name = f"algora-{args.version}.tar.gz"
    kit = "desktop-kit.tgz"
    run = json.loads(algora.fetch(f"{algora.API}/actions/runs/{args.run}"))
    assert run["head_sha"] == args.commit and run["id"] == args.run
    assert run["path"] == ".github/workflows/release.yml" and run["event"] == "workflow_dispatch"
    assert run["repository"]["full_name"] == algora.REPO
    with zipfile.ZipFile(args.bundle) as archive:
        files = {n: archive.read(n) for n in (name, kit)}
    hashes = {n: hashlib.sha256(data).hexdigest() for n, data in files.items()}
    digest = provenance(args.bundle, args.run, args.commit, hashes)
    for n, data in files.items():
        (home/n).write_bytes(data)
    doc = home/"desktop.json"
    doc.write_text(json.dumps(dict(repository=algora.REPO, version=args.version, run=args.run,
        commit=args.commit, certified=True, desktop_protocol=1, platform="linux-x86_64",
        sha256=hashes[name], kit_sha256=hashes[kit], artifact_sha256=digest,
        report_sha256=hashlib.sha256(b"LAB ONLY").hexdigest()), sort_keys=True))
    key = sp.check_output(["openssl", "genpkey", "-algorithm", "Ed25519"])
    pub = home/"lab.pub"
    algora.write(pub, sp.check_output(["openssl", "pkey", "-pubout"], input=key))
    fingerprint = algora.public_key(pub)[1]
    sig = sp.check_output(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", "/dev/stdin",
                           "-in", doc], input=key)
    del key
    (home/"desktop.sig").write_bytes(sig)
    verify(home, pub, args.version, fingerprint)
    # Ejecutar exclusivamente el código del checkout revisado y cotejarlo con el kit.
    with tarfile.open(home/kit) as tar:
        paths = {n: algora.HERE/n for n in ("algora.py", "install", "algora.desktop", "algora.svg",
                                            *(f"{s}.png" for s in algora.SIZES))}
        paths["portable/activate.py"] = Path(sys.modules["activate"].__file__)
        for n, path in paths.items():
            assert tar.extractfile("algora-desktop/"+n).read() == path.read_bytes(), n
    tag = "v"+args.version
    release = dict(draft=False, prerelease=False, tag_name=tag,
                   assets=[dict(name=n, digest="sha256:"+h) for n, h in hashes.items()])
    base = f"https://github.com/{algora.REPO}/releases/download/{tag}/"
    # Solo se simulan las respuestas de publicación y el estado de la CI de tag.
    responses = {algora.API+"/releases/tags/"+tag: json.dumps(release),
                 base+"desktop.json": doc.read_bytes(), base+"desktop.sig": sig, base+name: files[name],
                 algora.API+f"/actions/runs/{args.run}": json.dumps(dict(
                     run, event="push", head_branch=tag, status="completed", conclusion="success"))}
    listing = algora.API+f"/actions/runs/{args.run}/artifacts?name=algora-distribucion"
    responses[listing] = algora.fetch(listing)
    with patch.dict(os.environ, {"HOME": str(home), "PATH": "/usr/bin:/bin"}, clear=True):
        d = algora.Desktop()
        d.trust("pin", fingerprint, pub, args.version, hashes[name])
        with patch("algora.fetch", side_effect=lambda url, *args: responses[url]):
            with patch.dict(responses, {base+name: files[name][:1000]}):
                try:
                    d.install([])
                except RuntimeError as err:
                    assert "SHA" in str(err) and not d.committed.exists()
                else:
                    raise AssertionError("Descarga truncada aceptada")
            d.install([])
            assert d.selected()["digest"] == hashes[name]
            d.trust("revoke", fingerprint)
            try:
                d.verified(args.version, release)
            except RuntimeError as err:
                assert "revocado" in str(err)
            else:
                raise AssertionError("Firma revocada aceptada")
            d.action("uninstall")
    print("LAB: ZIP", digest, hashes, "instalación, truncado y revocación correctos")


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Se requieren aserciones")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("run", type=int)
    parser.add_argument("commit")
    parser.add_argument("version")
    os.umask(0o077)
    with tempfile.TemporaryDirectory() as tmp:
        main(parser.parse_args(), Path(tmp))
