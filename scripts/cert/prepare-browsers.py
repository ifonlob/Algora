#!/usr/bin/env python3
"""Prepara Google Chrome aislado (sin sudo ni perfiles personales) y verifica Brave y Chromium."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[2]
LAB = ROOT / ".retolab/g2"
CHROME_DIR = LAB / "chrome"
CHROME_BIN = CHROME_DIR / "opt/google/chrome/google-chrome"
CHROME_ELF = CHROME_DIR / "opt/google/chrome/chrome"


def run(cmd, *, cwd=None, check=True):
    return subprocess.run(cmd, cwd=cwd, text=True, capture_output=True, check=check)


def expected_apt_sha256(package: str) -> tuple[str, str]:
    info = run(["apt-cache", "show", package]).stdout
    version = None
    sha256 = None
    for block in info.strip().split("\n\n"):
        ver_m = re.search(r"^Version:\s*(\S+)$", block, re.M)
        sha_m = re.search(r"^SHA256:\s*([0-9a-fA-F]{64})$", block, re.M)
        if ver_m and sha_m:
            version = ver_m.group(1)
            sha256 = sha_m.group(1).lower()
            break
    if not version or not sha256:
        raise RuntimeError(f"No se pudo obtener Version/SHA256 de {package} desde apt-cache.")
    return version, sha256


def ensure_google_chrome(force: bool = False) -> dict:
    LAB.mkdir(parents=True, exist_ok=True)
    os.umask(0o077)
    deb_sha256 = None
    apt_version = None
    if force and CHROME_DIR.exists():
        shutil.rmtree(CHROME_DIR)

    if not CHROME_BIN.is_file():
        apt_version, expected_sha = expected_apt_sha256("google-chrome-stable")
        stage = LAB / "chrome-stage"
        if stage.exists():
            shutil.rmtree(stage)
        stage.mkdir(parents=True, mode=0o700)
        try:
            run(["apt-get", "download", "google-chrome-stable"], cwd=stage)
            debs = list(stage.glob("google-chrome-stable_*.deb"))
            if len(debs) != 1:
                raise RuntimeError(f"Se esperaba 1 .deb de google-chrome-stable, encontrados: {debs}")
            deb = debs[0]
            actual_sha = hashlib.sha256(deb.read_bytes()).hexdigest()
            if actual_sha != expected_sha:
                raise RuntimeError(
                    f"SHA-256 inesperado para {deb.name}: {actual_sha} != {expected_sha}"
                )
            deb_sha256 = actual_sha
            extracted = stage / "extracted"
            extracted.mkdir(mode=0o700)
            run(["dpkg-deb", "-x", str(deb), str(extracted)])
            if CHROME_DIR.exists():
                shutil.rmtree(CHROME_DIR)
            extracted.rename(CHROME_DIR)
        finally:
            shutil.rmtree(stage, ignore_errors=True)

    if not CHROME_BIN.is_file() or not CHROME_ELF.is_file():
        raise RuntimeError(f"Google Chrome no quedó instalado en {CHROME_BIN}")

    ldd_out = run(["ldd", str(CHROME_ELF)]).stdout
    missing = [line.strip() for line in ldd_out.splitlines() if "not found" in line]
    if missing:
        raise RuntimeError(f"Faltan librerías compartidas para Google Chrome: {missing}")

    version = run([str(CHROME_BIN), "--version"]).stdout.strip()
    return {
        "name": "Google Chrome",
        "path": str(CHROME_BIN),
        "version": version,
        "apt_version": apt_version,
        "deb_sha256": deb_sha256,
        "missing_libs": missing,
    }


def detect_brave() -> dict:
    for candidate in (
        os.environ.get("ALGORA_BRAVE_PATH"),
        shutil.which("brave-browser"),
        "/usr/bin/brave-browser",
        "/usr/bin/brave",
    ):
        if candidate and Path(candidate).is_file():
            version = run([candidate, "--version"]).stdout.strip()
            return {"name": "Brave Browser", "path": str(Path(candidate).resolve()), "version": version}
    return {"name": "Brave Browser", "path": None, "version": None}


def detect_playwright_chromium() -> dict:
    cache = Path.home() / ".cache/ms-playwright"
    candidates = sorted(cache.glob("chromium-*/chrome-linux*/chrome"), reverse=True)
    for cand in candidates:
        if cand.is_file():
            version = run([str(cand), "--version"]).stdout.strip()
            return {"name": "Playwright Chromium", "path": str(cand), "version": version}
    return {"name": "Playwright Chromium", "path": None, "version": None}


def smoke_test_isolated(browser_path: str) -> dict:
    with tempfile.TemporaryDirectory(prefix="algora-browser-smoke-", dir=LAB) as tmp:
        profile = Path(tmp) / "profile"
        profile.mkdir(mode=0o700)
        script = (
            "const { chromium } = require('./frontend/node_modules/playwright');"
            "(async () => {"
            "  const ctx = await chromium.launchPersistentContext(process.argv[2], {"
            "    executablePath: process.argv[1],"
            "    headless: false,"
            "    args: ['--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check'],"
            "  });"
            "  const page = await ctx.newPage();"
            "  await page.setContent('<html><body><h1 id=ok>algora-smoke</h1></body></html>');"
            "  const txt = await page.textContent('#ok');"
            "  await ctx.close();"
            "  if (txt !== 'algora-smoke') process.exit(2);"
            "  console.log('SMOKE_OK');"
            "})().catch((e) => { console.error(e); process.exit(1); });"
        )
        res = subprocess.run(
            ["node", "-e", script, browser_path, str(profile)],
            cwd=ROOT,
            text=True,
            capture_output=True,
            timeout=30,
            check=False,
        )
        ok = res.returncode == 0 and "SMOKE_OK" in res.stdout
        return {
            "ok": ok,
            "returncode": res.returncode,
            "stderr_tail": (res.stderr or "").strip().splitlines()[-3:],
        }

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--status", action="store_true", help="Solo inspecciona sin descargar Chrome")
    parser.add_argument("--force", action="store_true", help="Reinstala Google Chrome aislado")
    parser.add_argument("--no-smoke", action="store_true", help="Omite la prueba de arranque aislado")
    args = parser.parse_args()

    if args.status:
        chrome = {
            "name": "Google Chrome",
            "path": str(CHROME_BIN) if CHROME_BIN.is_file() else None,
            "version": run([str(CHROME_BIN), "--version"]).stdout.strip() if CHROME_BIN.is_file() else None,
        }
    else:
        chrome = ensure_google_chrome(force=args.force)

    brave = detect_brave()
    chromium = detect_playwright_chromium()

    report = {"browsers": [chrome, brave, chromium]}
    if not args.no_smoke:
        for entry in report["browsers"]:
            if entry["path"]:
                entry["isolated_smoke"] = smoke_test_isolated(entry["path"])

    print(json.dumps(report, indent=2, ensure_ascii=False))
    missing = [b["name"] for b in report["browsers"] if not b["path"]]
    failed = [b["name"] for b in report["browsers"] if b.get("isolated_smoke", {}).get("ok") is False]
    if missing or failed:
        print(f"ERROR: faltan={missing}, fallo_smoke={failed}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
