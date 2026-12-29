"""Preparar el mensaje para la firma externa del responsable de certificación."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile

from algora import API, REPO, fetch, require, version


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("run", type=int)
    parser.add_argument("report", type=Path)
    parser.add_argument("--certification-approved", action="store_true", required=True)
    args = parser.parse_args()
    match = re.fullmatch(r"algora-(.+)\.tar\.gz", args.archive.name)
    require(match, "Se necesita el tarball nativo.")
    v = match[1]
    version(v)
    run = json.loads(fetch(f"{API}/actions/runs/{args.run}"))
    require(run["path"] == ".github/workflows/release.yml" and run["event"] == "push"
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
    data = dict(repository=REPO, version=v, commit=sha, run=args.run, certified=True,
                desktop_protocol=1, platform="linux-x86_64",
                sha256=digest, report_sha256=hashlib.sha256(args.report.read_bytes()).hexdigest())
    with (args.archive.parent / "desktop.json").open("x") as stream:
        json.dump(data, stream, sort_keys=True)


if __name__ == "__main__":
    main()
