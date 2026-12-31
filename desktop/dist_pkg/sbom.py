#!/usr/bin/env python3
"""Generador determinista de SBOM CycloneDX 1.5 JSON sin rutas locales del anfitrión."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import tomllib
from urllib.parse import quote
import xml.etree.ElementTree as ET

REPO_ROOT = Path(__file__).resolve().parents[2]
SPEC_VERSION = "1.5"
BOM_FORMAT = "CycloneDX"
VERSION_RE = re.compile(r"^[0-9][0-9A-Za-z.+~-]*$")
MAVEN_MANAGED_VERSION = "managed-by-spring-boot-bom"


def _validate_version(raw: str) -> str:
    if not VERSION_RE.fullmatch(raw) or len(raw) > 64:
        raise ValueError(f"Versión inválida: {raw!r}")
    return raw


def _purl_cargo(name: str, version: str) -> str:
    return f"pkg:cargo/{quote(name, safe='')}@{quote(version, safe='')}"


def _purl_npm(name: str, version: str) -> str:
    if name.startswith("@") and "/" in name:
        scope, pkg = name.split("/", 1)
        return f"pkg:npm/{quote(scope, safe='')}/{quote(pkg, safe='')}@{quote(version, safe='')}"
    return f"pkg:npm/{quote(name, safe='')}@{quote(version, safe='')}"


def _purl_maven(group: str, artifact: str, version: str | None) -> str:
    base = f"pkg:maven/{quote(group, safe='.')}/{quote(artifact, safe='.-_')}"
    return f"{base}@{quote(version, safe='')}" if version else base


def _parse_cargo_lock(path: Path) -> list[dict]:
    data = tomllib.loads(path.read_text(encoding="utf-8"))
    components = []
    for pkg in data.get("package", []):
        name = pkg.get("name")
        version = pkg.get("version")
        if not name or not version:
            continue
        # Omitir los crates locales propios (se añaden como componentes de aplicación).
        if pkg.get("source") is None:
            continue
        comp = {
            "type": "library",
            "name": name,
            "version": version,
            "purl": _purl_cargo(name, version),
            "scope": "required",
        }
        checksum = pkg.get("checksum")
        if isinstance(checksum, str) and re.fullmatch(r"[0-9a-f]{64}", checksum):
            comp["hashes"] = [{"alg": "SHA-256", "content": checksum}]
        components.append(comp)
    return components


def _parse_npm_lock(path: Path) -> list[dict]:
    data = json.loads(path.read_text(encoding="utf-8"))
    packages = data.get("packages", {})
    components = []
    seen = set()
    for key, info in packages.items():
        if not key or not isinstance(info, dict):
            continue
        if info.get("dev") is True or info.get("devOptional") is True:
            continue
        version = info.get("version")
        if not isinstance(version, str) or not version:
            continue
        name = info.get("name")
        if not isinstance(name, str) or not name:
            marker = "node_modules/"
            idx = key.rfind(marker)
            name = key[idx + len(marker):] if idx >= 0 else key
        ident = (name, version)
        if ident in seen:
            continue
        seen.add(ident)
        comp = {
            "type": "library",
            "name": name,
            "version": version,
            "purl": _purl_npm(name, version),
            "scope": "required",
        }
        integrity = info.get("integrity")
        if isinstance(integrity, str) and integrity.startswith("sha512-"):
            try:
                raw_digest = base64.b64decode(integrity[len("sha512-"):], validate=True)
                if len(raw_digest) == 64:
                    comp["hashes"] = [{"alg": "SHA-512", "content": raw_digest.hex()}]
            except ValueError:
                pass
        components.append(comp)
    return components


def _parse_maven_pom(path: Path) -> list[dict]:
    tree = ET.parse(path)
    root = tree.getroot()
    ns = ""
    if root.tag.startswith("{"):
        ns = root.tag.split("}", 1)[0] + "}"

    def text_of(parent: ET.Element | None, tag: str) -> str | None:
        if parent is None:
            return None
        el = parent.find(f"{ns}{tag}")
        if el is None or el.text is None:
            return None
        val = el.text.strip()
        return val or None

    components = []
    parent = root.find(f"{ns}parent")
    parent_group = text_of(parent, "groupId")
    parent_artifact = text_of(parent, "artifactId")
    parent_version = text_of(parent, "version")
    if parent_group and parent_artifact and parent_version:
        components.append({
            "type": "framework",
            "group": parent_group,
            "name": parent_artifact,
            "version": parent_version,
            "purl": _purl_maven(parent_group, parent_artifact, parent_version),
            "scope": "required",
        })

    deps = root.find(f"{ns}dependencies")
    if deps is not None:
        for dep in deps.findall(f"{ns}dependency"):
            scope = text_of(dep, "scope") or "compile"
            if scope in ("test", "provided"):
                continue
            group = text_of(dep, "groupId")
            artifact = text_of(dep, "artifactId")
            explicit_version = text_of(dep, "version")
            if not group or not artifact:
                continue
            # Nunca atribuir la versión del <parent> a dependencias gestionadas por el BOM
            # (p. ej. Flyway o PostgreSQL JDBC tienen su propia versión distinta a 3.5.16).
            if explicit_version:
                version = explicit_version
                purl = _purl_maven(group, artifact, explicit_version)
            else:
                version = MAVEN_MANAGED_VERSION
                purl = _purl_maven(group, artifact, None)
            components.append({
                "type": "library",
                "group": group,
                "name": artifact,
                "version": version,
                "purl": purl,
                "scope": "required",
            })
    return components


def _first_party_components(repo_root: Path, app_version: str) -> list[dict]:
    cargo_meta = tomllib.loads((repo_root / "desktop/tauri/Cargo.toml").read_text(encoding="utf-8"))
    rust_ver = cargo_meta.get("workspace", {}).get("package", {}).get("version", app_version)
    ext_manifest = json.loads((repo_root / "extension/manifest.portable.json").read_text(encoding="utf-8"))
    ext_ver = ext_manifest.get("version", "0.1.0")
    return [
        {
            "type": "application",
            "group": "es.algora",
            "name": "algora-desktop",
            "version": app_version,
            "purl": f"pkg:generic/algora-desktop@{quote(app_version, safe='')}",
        },
        {
            "type": "application",
            "group": "es.algora",
            "name": "algora-bridge-host",
            "version": rust_ver,
            "purl": f"pkg:generic/algora-bridge-host@{quote(rust_ver, safe='')}",
        },
        {
            "type": "application",
            "group": "es.algora",
            "name": "algora-judge-bridge",
            "version": ext_ver,
            "purl": f"pkg:generic/algora-judge-bridge@{quote(ext_ver, safe='')}",
        },
    ]


def _deterministic_uuid_v5(seed: bytes) -> str:
    # RFC 9562 / 4122 UUIDv5 basado en SHA-1 sobre el hash canónico de componentes.
    digest = bytearray(hashlib.sha1(b"algora-sbom:" + seed).digest()[:16])
    digest[6] = (digest[6] & 0x0F) | 0x50
    digest[8] = (digest[8] & 0x3F) | 0x80
    hx = digest.hex()
    return f"urn:uuid:{hx[0:8]}-{hx[8:12]}-{hx[12:16]}-{hx[16:20]}-{hx[20:32]}"


def build_sbom(version: str, repo_root: Path = REPO_ROOT) -> dict:
    ver = _validate_version(version)
    components = []
    components.extend(_first_party_components(repo_root, ver))
    components.extend(_parse_cargo_lock(repo_root / "desktop/tauri/Cargo.lock"))
    components.extend(_parse_npm_lock(repo_root / "frontend/package-lock.json"))
    components.extend(_parse_maven_pom(repo_root / "backend/pom.xml"))

    components.sort(
        key=lambda c: (
            c.get("type", ""),
            c.get("purl", ""),
            c.get("group", ""),
            c.get("name", ""),
            c.get("version", ""),
        )
    )
    serial_seed = json.dumps(components, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return {
        "bomFormat": BOM_FORMAT,
        "specVersion": SPEC_VERSION,
        "serialNumber": _deterministic_uuid_v5(serial_seed),
        "version": 1,
        "metadata": {
            "component": {
                "type": "application",
                "group": "es.algora",
                "name": "algora-desktop-distribution",
                "version": ver,
                "licenses": [{"license": {"id": "MIT"}}],
            },
            "tools": [
                {
                    "vendor": "Algora",
                    "name": "algora-sbom-generator",
                    "version": "1",
                }
            ],
        },
        "components": components,
    }


def write_sbom(version: str, output: Path, repo_root: Path = REPO_ROOT) -> Path:
    bom = build_sbom(version, repo_root=repo_root)
    output.parent.mkdir(parents=True, exist_ok=True)
    raw = (json.dumps(bom, indent=2, sort_keys=True, ensure_ascii=False) + "\n").encode("utf-8")
    output.write_bytes(raw)
    return output


def main() -> int:
    parser = argparse.ArgumentParser(description="Genera SBOM CycloneDX 1.5 determinista para Algora Desktop.")
    parser.add_argument("--version", required=True, help="Versión del paquete (ej. 1.2.0-rc.1)")
    parser.add_argument("--out", required=True, type=Path, help="Ruta de salida del JSON CycloneDX")
    parser.add_argument("--repo-root", default=REPO_ROOT, type=Path, help="Raíz del repositorio")
    args = parser.parse_args()
    out = write_sbom(args.version, args.out, repo_root=args.repo_root)
    print(hashlib.sha256(out.read_bytes()).hexdigest(), out.name)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
