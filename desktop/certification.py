"""Preparar el mensaje para la firma externa del responsable de certificación."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile
import zipfile

from algora import API, REPO, fetch, require, version


def provenance(bundle, run_id, sha, files):
    listing = json.loads(fetch(f"{API}/actions/runs/{run_id}/artifacts?name=algora-distribucion"))
    candidates = [a for a in listing["artifacts"] if a["name"] == "algora-distribucion"
                  and not a["expired"] and a["workflow_run"]["id"] == run_id
                  and a["workflow_run"]["head_sha"] == sha]
    require(len(candidates) == 1, "Artefacto de CI ausente o ambiguo.")
    with bundle.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
        require(candidates[0]["digest"] == "sha256:" + digest, "ZIP distinto del artefacto de CI.")
        stream.seek(0)
        with zipfile.ZipFile(stream) as archive:
            for name, expected in files.items():
                require(archive.namelist().count(name) == 1, "Archivo ausente o duplicado en CI.")
                with archive.open(name) as src:
                    require(hashlib.file_digest(src, "sha256").hexdigest() == expected,
                            "El archivo local difiere de la CI: " + name)
    return digest


def accepted(report, identity):
    """El acta de aceptación identifica exactamente los binarios ensayados."""
    raw = report.read_bytes()
    record = json.loads(raw)
    require(record.get("decision") == "GO" and type(record.get("run")) is int
            and all(record.get(k) == v for k, v in identity.items())
            and isinstance(record.get("evidence"), str) and record["evidence"].strip(),
            "Acta de aceptación ausente o de otro candidato.")
    return hashlib.sha256(raw).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("run", type=int)
    parser.add_argument("report", type=Path)
    parser.add_argument("--ci-zip", type=Path, required=True)
    parser.add_argument("--certification-approved", action="store_true", required=True)
    args = parser.parse_args()
    match = re.fullmatch(r"algora-(.+)\.tar\.gz", args.archive.name)
    require(match, "Se necesita el tarball nativo.")
    v = match[1]
    version(v)
    run = json.loads(fetch(f"{API}/actions/runs/{args.run}"))
    require(run["id"] == args.run and run["path"] == ".github/workflows/release.yml" and run["event"] == "push"
            and run["head_branch"] == "v" + v and run["status"] == "completed"
            and run["conclusion"] == "success" and run["repository"]["full_name"] == REPO,
            "La CI del tag no está aprobada.")
    sha = run["head_sha"]
    with tarfile.open(args.archive) as archive:
        changelog = archive.extractfile(f"algora-{v}/CHANGELOG.md").read(200).decode(errors="replace")
        require(changelog.startswith(f"# Algora {v}\n\nRevisión: {sha}."), "Revisión incorrecta.")
    require(args.report.stat().st_size > 0, "Falta el informe.")
    with args.archive.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    kit = args.archive.parent / "desktop-kit.tgz"
    require(kit.is_file() and not kit.is_symlink() and kit.stat().st_size, "Falta el kit de la CI.")
    kit_hash = hashlib.sha256(kit.read_bytes()).hexdigest()
    bundle = provenance(args.ci_zip, args.run, sha, {kit.name: kit_hash, args.archive.name: digest})
    identity = dict(repository=REPO, version=v, commit=sha, run=args.run,
                    kit_sha256=kit_hash, artifact_sha256=bundle, sha256=digest)
    data = dict(identity, certified=True, desktop_protocol=1, platform="linux-x86_64",
                report_sha256=accepted(args.report, identity))
    with (args.archive.parent / "desktop.json").open("x") as stream:
        json.dump(data, stream, sort_keys=True)


if __name__ == "__main__":
    main()
