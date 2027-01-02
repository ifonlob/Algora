#!/usr/bin/env python3
"""Empaquetador determinista Linux (.deb + AppDir/AppImage opcional) y SBOM para Algora Desktop."""
from __future__ import annotations

import argparse
import gzip
import hashlib
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import tempfile

HERE = Path(__file__).resolve().parent
DESKTOP_DIR = HERE.parent
REPO_ROOT = DESKTOP_DIR.parent
ICON_SIZES = (16, 24, 32, 48, 64, 128, 256, 512)
VERSION_RE = re.compile(r"^[0-9][0-9A-Za-z.+~-]*$")
EPOCH_RE = re.compile(r"^[0-9]+$", re.ASCII)
DEFAULT_SOURCE_DATE_EPOCH = 1700000000

KIT_FILES = (
    "install",
    "algora.py",
    "native_messaging.py",
    "algora.desktop",
    "algora.svg",
    "README.md",
    "UAT.md",
    *(f"{s}.png" for s in ICON_SIZES),
)


def _source_date_epoch() -> int:
    raw = os.environ.get("SOURCE_DATE_EPOCH")
    if raw is None or raw == "":
        return DEFAULT_SOURCE_DATE_EPOCH
    stripped = raw.strip()
    if not EPOCH_RE.fullmatch(stripped):
        raise ValueError(f"SOURCE_DATE_EPOCH inválido: {raw!r}")
    return int(stripped)


def _validate_version(raw: str) -> str:
    if not VERSION_RE.fullmatch(raw) or len(raw) > 64:
        raise ValueError(f"Versión inválida para paquete Linux: {raw!r}")
    return raw


def _validate_executable(path: Path, label: str) -> Path:
    if not os.path.lexists(path):
        raise ValueError(f"Binario {label} inexistente: {path}")
    info = path.lstat()
    if path.is_symlink() or not stat.S_ISREG(info.st_mode):
        raise ValueError(f"El binario {label} debe ser un archivo regular (no symlink): {path}")
    # Cargo enlaza de forma dura target/release/<bin> con target/release/deps/<bin>-<hash>.
    is_cargo_release = tuple(path.resolve().parts[-3:-1]) == ("target", "release")
    if not is_cargo_release and info.st_nlink != 1:
        raise ValueError(f"El binario {label} no debe tener enlaces duros: {path}")
    if info.st_mode & 0o002:
        raise ValueError(f"El binario {label} no debe ser escribible por otros: {path}")
    if info.st_size == 0:
        raise ValueError(f"El binario {label} está vacío: {path}")
    if not os.access(path, os.X_OK):
        raise ValueError(f"El binario {label} no tiene permiso de ejecución: {path}")
    return path


def _copy_file(src: Path, dst: Path, mode: int, epoch: int) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, dst)
    os.chmod(dst, mode)
    os.utime(dst, (epoch, epoch))


def _write_text(dst: Path, text: str, mode: int, epoch: int) -> None:
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(text.encode("utf-8"))
    os.chmod(dst, mode)
    os.utime(dst, (epoch, epoch))


def _debian_version(version: str) -> str:
    # Un sufijo SemVer tras '-' sería revisión Debian (posterior a la estable);
    # '~' lo convierte en prepublicación ordenada antes de la versión estable.
    return version.replace("-", "~")


def _normalize_tree_modes(root: Path) -> None:
    # Los directorios de distribución son siempre 0755, independientemente de la umask.
    for dirpath, dirnames, _filenames in os.walk(root):
        os.chmod(dirpath, 0o755)
        for dn in dirnames:
            os.chmod(Path(dirpath) / dn, 0o755)


def _normalize_tree_mtimes(root: Path, epoch: int) -> None:
    for dirpath, dirnames, filenames in os.walk(root, topdown=False):
        dp = Path(dirpath)
        for fn in filenames:
            os.utime(dp / fn, (epoch, epoch), follow_symlinks=False)
        for dn in dirnames:
            os.utime(dp / dn, (epoch, epoch), follow_symlinks=False)
    os.utime(root, (epoch, epoch), follow_symlinks=False)


def _desktop_entry(exec_prefix: str) -> str:
    return f"""[Desktop Entry]
Type=Application
Name=Algora
Comment=Practicar programación en el cuaderno local
Icon=algora
Exec={exec_prefix} open
Terminal=false
Categories=Education;
StartupWMClass=algora
Actions=Manage;Bridge;

[Desktop Action Bridge]
Name=Ajustes con barra de extensiones
Exec={exec_prefix} bridge

[Desktop Action Manage]
Name=Mantenimiento de Algora
Exec={exec_prefix} manage
"""


def _populate_fhs_payload(prefix_root: Path, algora_bin: Path, bridge_host_bin: Path, epoch: int,
                          *, desktop_exec: str = "/usr/bin/algora") -> None:
    lib_dir = prefix_root / "usr/lib/algora-desktop"
    for name in KIT_FILES:
        mode = 0o755 if name in ("install", "algora.py") else 0o644
        _copy_file(DESKTOP_DIR / name, lib_dir / name, mode, epoch)
    _copy_file(REPO_ROOT / "scripts/portable/activate.py", lib_dir / "portable/activate.py", 0o644, epoch)
    _copy_file(REPO_ROOT / "LICENSE", lib_dir / "LICENSE", 0o644, epoch)
    _copy_file(algora_bin, lib_dir / "algora", 0o755, epoch)
    _copy_file(bridge_host_bin, lib_dir / "algora-bridge-host", 0o755, epoch)

    wrapper = (
        "#!/bin/sh\n"
        "set -eu\n"
        'exec /usr/bin/python3 -I /usr/lib/algora-desktop/algora.py "$@"\n'
    )
    _write_text(prefix_root / "usr/bin/algora", wrapper, 0o755, epoch)

    _write_text(prefix_root / "usr/share/applications/algora.desktop", _desktop_entry(desktop_exec), 0o644, epoch)
    for size in ICON_SIZES:
        _copy_file(
            DESKTOP_DIR / f"{size}.png",
            prefix_root / f"usr/share/icons/hicolor/{size}x{size}/apps/algora.png",
            0o644,
            epoch,
        )
    _copy_file(
        DESKTOP_DIR / "algora.svg",
        prefix_root / f"usr/share/icons/hicolor/scalable/apps/algora.svg",
        0o644,
        epoch,
    )


def _validate_desktop_file(path: Path, *, required: bool = False) -> None:
    validator = shutil.which("desktop-file-validate")
    if not validator:
        if required:
            raise RuntimeError("desktop-file-validate no está disponible en PATH.")
        print(f"AVISO: desktop-file-validate ausente; omitida validación de {path.name}", file=sys.stderr)
        return
    subprocess.run([validator, str(path)], check=True)


def build_deb(version: str, algora_bin: Path, bridge_host_bin: Path, out_dir: Path, epoch: int,
              *, require_desktop_validate: bool = False) -> Path:
    deb_path = out_dir / f"algora-desktop_{_debian_version(version)}_amd64.deb"
    with tempfile.TemporaryDirectory(prefix="algora-deb-") as tmp:
        stage = Path(tmp) / "pkg"
        _populate_fhs_payload(stage, algora_bin, bridge_host_bin, epoch, desktop_exec="/usr/bin/algora")
        _validate_desktop_file(stage / "usr/share/applications/algora.desktop", required=require_desktop_validate)

        control_text = (
            "Package: algora-desktop\n"
            f"Version: {_debian_version(version)}\n"
            "Section: education\n"
            "Priority: optional\n"
            "Architecture: amd64\n"
            "Maintainer: Algora Project <https://github.com/ifonlob/Algora>\n"
            "Depends: libwebkit2gtk-4.1-0, libgtk-3-0t64 | libgtk-3-0, python3 (>= 3.10)\n"
            "Recommends: bubblewrap, gdb, gcc, g++, python3-gi, gir1.2-gtk-4.0\n"
            "Description: Algora Desktop autonomous workspace shell\n"
            " Standalone desktop shell (Tauri 2) and Native Messaging host\n"
            " for Algora competitive programming practice.\n"
        )
        _write_text(stage / "DEBIAN/control", control_text, 0o644, epoch)
        os.chmod(stage / "DEBIAN", 0o755)
        _normalize_tree_modes(stage)
        _normalize_tree_mtimes(stage, epoch)

        env = dict(os.environ, SOURCE_DATE_EPOCH=str(epoch), TZ="UTC", LC_ALL="C")
        subprocess.run(
            ["dpkg-deb", "--root-owner-group", "--uniform-compression", "-Zxz", "--build", str(stage), str(deb_path)],
            check=True,
            env=env,
            stdout=subprocess.DEVNULL,
        )
        os.chmod(deb_path, 0o644)
        os.utime(deb_path, (epoch, epoch))
    return deb_path


def build_appdir_bundle(
    version: str,
    algora_bin: Path,
    bridge_host_bin: Path,
    out_dir: Path,
    epoch: int,
    *,
    build_appimage: bool = False,
    require_desktop_validate: bool = False,
) -> tuple[Path, Path | None]:
    tool = None
    if build_appimage:
        tool = shutil.which("appimagetool")
        if not tool:
            raise RuntimeError(
                "appimagetool no está instalado en este sistema; no se genera un AppImage ficticio."
            )

    appdir_tar = out_dir / f"algora-desktop-{version}-linux-x86_64.appdir.tar.gz"
    appimage_path: Path | None = None

    with tempfile.TemporaryDirectory(prefix="algora-appdir-") as tmp:
        appdir = Path(tmp) / "Algora.AppDir"
        _populate_fhs_payload(appdir, algora_bin, bridge_host_bin, epoch, desktop_exec="AppRun")
        app_run = (
            "#!/bin/sh\n"
            "set -eu\n"
            'APPDIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)\n'
            'exec /usr/bin/python3 -I "$APPDIR/usr/lib/algora-desktop/algora.py" "$@"\n'
        )
        _write_text(appdir / "AppRun", app_run, 0o755, epoch)
        _write_text(appdir / "algora.desktop", _desktop_entry("AppRun"), 0o644, epoch)
        _validate_desktop_file(appdir / "algora.desktop", required=require_desktop_validate)
        _copy_file(DESKTOP_DIR / "algora.svg", appdir / "algora.svg", 0o644, epoch)
        # .DirIcon regular (evita symlinks rotos fuera de AppDir).
        _copy_file(DESKTOP_DIR / "256.png", appdir / ".DirIcon", 0o644, epoch)
        _normalize_tree_modes(appdir)
        _normalize_tree_mtimes(appdir, epoch)

        def clean_filter(info: tarfile.TarInfo) -> tarfile.TarInfo:
            info.uid = 0
            info.gid = 0
            info.uname = ""
            info.gname = ""
            info.mtime = epoch
            if info.isdir():
                info.mode = 0o755
            return info

        with appdir_tar.open("wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0) as gz, \
                tarfile.open(fileobj=gz, mode="w", format=tarfile.PAX_FORMAT) as archive:
            all_paths = sorted(appdir.rglob("*"), key=lambda p: p.relative_to(appdir).as_posix())
            root_info = archive.gettarinfo(str(appdir), arcname="Algora.AppDir")
            archive.addfile(clean_filter(root_info))
            for item in all_paths:
                rel = f"Algora.AppDir/{item.relative_to(appdir).as_posix()}"
                info = archive.gettarinfo(str(item), arcname=rel)
                info = clean_filter(info)
                if item.is_file():
                    with item.open("rb") as fh:
                        archive.addfile(info, fh)
                else:
                    archive.addfile(info)

        os.chmod(appdir_tar, 0o644)
        os.utime(appdir_tar, (epoch, epoch))

        if build_appimage and tool is not None:
            appimage_path = out_dir / f"Algora-{version}-x86_64.AppImage"
            env = dict(os.environ, ARCH="x86_64", SOURCE_DATE_EPOCH=str(epoch))
            subprocess.run([tool, str(appdir), str(appimage_path)], check=True, env=env)
            os.chmod(appimage_path, 0o755)
            os.utime(appimage_path, (epoch, epoch))

    return appdir_tar, appimage_path


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def build_all(version: str, algora_bin: Path, bridge_host_bin: Path, out_dir: Path,
              *, build_appimage: bool = False, require_desktop_validate: bool = False) -> list[Path]:
    if str(DESKTOP_DIR) not in sys.path:
        sys.path.insert(0, str(DESKTOP_DIR))
    from dist_pkg.sbom import write_sbom

    ver = _validate_version(version)
    shell = _validate_executable(algora_bin, "algora")
    host = _validate_executable(bridge_host_bin, "algora-bridge-host")
    epoch = _source_date_epoch()

    # Comprobar dependencias externas ANTES de escribir ningún artefacto (fail-closed / atómico).
    if build_appimage and not shutil.which("appimagetool"):
        raise RuntimeError(
            "appimagetool no está instalado en este sistema; no se genera un AppImage ficticio."
        )
    if require_desktop_validate and not shutil.which("desktop-file-validate"):
        raise RuntimeError("desktop-file-validate no está disponible en PATH.")

    out_dir.mkdir(parents=True, exist_ok=True)
    artifacts: list[Path] = []
    artifacts.append(
        build_deb(ver, shell, host, out_dir, epoch, require_desktop_validate=require_desktop_validate)
    )
    appdir_tar, appimage = build_appdir_bundle(
        ver, shell, host, out_dir, epoch,
        build_appimage=build_appimage,
        require_desktop_validate=require_desktop_validate,
    )
    artifacts.append(appdir_tar)
    if appimage is not None:
        artifacts.append(appimage)
    sbom_path = write_sbom(ver, out_dir / f"algora-desktop-{ver}.cdx.json", repo_root=REPO_ROOT)
    os.utime(sbom_path, (epoch, epoch))
    artifacts.append(sbom_path)

    sums_lines = [f"{_sha256_file(p)}  {p.name}\n" for p in sorted(artifacts, key=lambda x: x.name)]
    sums_path = out_dir / "SHA256SUMS"
    sums_path.write_bytes("".join(sums_lines).encode("utf-8"))
    os.utime(sums_path, (epoch, epoch))
    return artifacts


def main() -> int:
    if str(DESKTOP_DIR) not in sys.path:
        sys.path.insert(0, str(DESKTOP_DIR))

    parser = argparse.ArgumentParser(description="Construye artefactos Linux deterministas (.deb, AppDir, SBOM).")
    parser.add_argument("--version", required=True, help="Versión del paquete (ej. 1.2.0-rc.1)")
    parser.add_argument("--algora-bin", required=True, type=Path, help="Ruta al binario release `algora`")
    parser.add_argument("--bridge-host-bin", required=True, type=Path, help="Ruta al binario `algora-bridge-host`")
    parser.add_argument("--out", required=True, type=Path, help="Directorio de salida")
    parser.add_argument("--build-appimage", action="store_true", help="Invoca appimagetool si está disponible")
    parser.add_argument("--require-desktop-validate", action="store_true",
                        help="Falla si desktop-file-validate no está instalado")
    args = parser.parse_args()

    artifacts = build_all(
        args.version,
        args.algora_bin,
        args.bridge_host_bin,
        args.out,
        build_appimage=args.build_appimage,
        require_desktop_validate=args.require_desktop_validate,
    )
    for item in sorted(artifacts, key=lambda x: x.name):
        print(f"{_sha256_file(item)}  {item.name}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
