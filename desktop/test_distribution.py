import hashlib
import json
from pathlib import Path
import subprocess as sp
import tempfile
import unittest
from unittest.mock import patch
import zipfile

from certification import accepted, provenance
from verify_kit import verify


class Distribution(unittest.TestCase):
    def test_exact_acceptance(self):
        identity = dict(repository="ifonlob/Algora", version="1.2.3", commit="a"*40, run=12,
                        kit_sha256="b"*64, artifact_sha256="c"*64, sha256="d"*64)
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp)/"acceptance.json"
            record = dict(identity, decision="GO", evidence="test")
            report.write_text(json.dumps(record))
            self.assertEqual(accepted(report, identity), hashlib.sha256(report.read_bytes()).hexdigest())
            for field in record:
                report.write_text(json.dumps({**record, field: ""}))
                with self.assertRaises(RuntimeError):
                    accepted(report, identity)

    def test_artifact_and_signed_bootstrap(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            bundle = root/"ci.zip"
            files = {}
            with zipfile.ZipFile(bundle, "x") as archive:
                for name in ("desktop-kit.tgz", "algora-1.2.3.tar.gz"):
                    raw = name.encode()
                    archive.writestr(name, raw)
                    (root/name).write_bytes(raw)
                    files[name] = hashlib.sha256(raw).hexdigest()
            digest = hashlib.sha256(bundle.read_bytes()).hexdigest()
            artifact = dict(name="algora-distribucion", expired=False, digest="sha256:"+digest,
                            workflow_run=dict(id=42, head_sha="a"*40))
            with patch("certification.fetch", return_value=json.dumps(dict(artifacts=[artifact]))):
                self.assertEqual(provenance(bundle, 42, "a"*40, files), digest)
                with self.assertRaises(RuntimeError):
                    provenance(bundle, 42, "a"*40, {"desktop-kit.tgz": "0"*64})
                bundle.write_bytes(b"otro")
                with self.assertRaises(RuntimeError):
                    provenance(bundle, 42, "a"*40, files)
            doc = root/"desktop.json"
            doc.write_text(json.dumps(dict(repository="ifonlob/Algora", version="1.2.3", certified=True,
                run=42, commit="a"*40, artifact_sha256=digest, report_sha256="b"*64,
                desktop_protocol=1, platform="linux-x86_64", kit_sha256=files["desktop-kit.tgz"],
                sha256=files["algora-1.2.3.tar.gz"])))
            key, pub = root/"key", root/"pub"
            sp.run(["openssl", "genpkey", "-algorithm", "Ed25519", "-out", key], check=True)
            sp.run(["openssl", "pkey", "-in", key, "-pubout", "-out", pub], check=True)
            sp.run(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", key,
                    "-in", doc, "-out", root/"desktop.sig"], check=True)
            fingerprint = hashlib.sha256(sp.check_output(
                ["openssl", "pkey", "-pubin", "-in", pub, "-outform", "DER"])).hexdigest()
            verify(root, pub, "1.2.3", fingerprint)
            with self.assertRaises(ValueError):
                verify(root, pub, "1.2.3", "0"*64)
            with self.assertRaises(ValueError):
                verify(root, pub, "1.2.4", fingerprint)
            (root/"desktop-kit.tgz").write_bytes(b"otro")
            with self.assertRaises(ValueError):
                verify(root, pub, "1.2.3", fingerprint)
            (root/"desktop-kit.tgz").write_bytes(b"desktop-kit.tgz")
            data = json.loads(doc.read_bytes())
            del data["artifact_sha256"]
            doc.write_text(json.dumps(data))
            sp.run(["openssl", "pkeyutl", "-sign", "-rawin", "-inkey", key,
                    "-in", doc, "-out", root/"desktop.sig"], check=True)
            with self.assertRaises(ValueError):
                verify(root, pub, "1.2.3", fingerprint)
