"""Instalador y desinstalador seguro del manifiesto Native Messaging de Algora Judge Bridge."""
from contextlib import contextmanager
import errno
import grp
import json
import os
from pathlib import Path
import pwd
import re
import secrets
import stat
from typing import Iterator

HOST_NAME = "es.algora.judge_bridge"
MANIFEST_FILENAME = f"{HOST_NAME}.json"
EXT_ID_RE = re.compile(r"^[a-p]{32}$")

CHROMIUM_MANIFEST_DIRS = {
    "brave": ("BraveSoftware", "Brave-Browser", "NativeMessagingHosts"),
    "chrome": ("google-chrome", "NativeMessagingHosts"),
    "chromium": ("chromium", "NativeMessagingHosts"),
    "edge": ("microsoft-edge", "NativeMessagingHosts"),
    "vivaldi": ("vivaldi", "NativeMessagingHosts"),
    "opera": ("opera", "NativeMessagingHosts"),
}


def _default_config_home():
    xdg = os.environ.get("XDG_CONFIG_HOME")
    if xdg and Path(xdg).is_absolute():
        return Path(xdg)
    return Path.home() / ".config"


def _validate_host_binary(host_binary):
    raw = str(host_binary)
    if any(seg in (".", "..") for seg in re.split(r"[/\\]", raw)):
        raise ValueError("La ruta del host nativo no admite segmentos relativos.")
    path = Path(raw)
    if not path.is_absolute():
        raise ValueError("La ruta del host nativo debe ser absoluta.")
    info = path.lstat()
    if not stat.S_ISREG(info.st_mode) or path.is_symlink():
        raise ValueError("El host nativo debe ser un archivo regular, no un enlace simbólico.")
    if info.st_nlink != 1:
        raise ValueError("El host nativo no debe tener enlaces duros.")
    if info.st_uid != os.getuid():
        raise ValueError("El host nativo debe pertenecer al usuario actual.")
    if info.st_mode & 0o022:
        raise ValueError("El host nativo no debe permitir escritura a grupo u otros.")
    if not os.access(path, os.X_OK):
        raise ValueError("El host nativo debe ser ejecutable.")
    return str(path)


def _validate_extension_ids(extension_ids):
    if not extension_ids:
        raise ValueError("Se requiere al menos un identificador de extensión autorizado.")
    cleaned = []
    for raw in extension_ids:
        if not isinstance(raw, str) or not EXT_ID_RE.fullmatch(raw):
            raise ValueError(f"Identificador de extensión inválido: {raw!r}")
        if raw not in cleaned:
            cleaned.append(raw)
    return cleaned


def _has_posix_acl(fd: int) -> bool:
    listxattr = getattr(os, "listxattr", None)
    if listxattr is None:
        return True
    try:
        return "system.posix_acl_access" in listxattr(fd)
    except OSError as error:
        if error.errno in (errno.ENOTSUP, errno.EOPNOTSUPP, errno.ENOSYS):
            return False
        return True


def _is_private_user_group(uid: int, gid: int) -> bool:
    """Aceptar 0o020 solo si gid es el User Private Group exclusivo del usuario."""
    try:
        pw = pwd.getpwuid(uid)
        gr = grp.getgrgid(gid)
        if gid != pw.pw_gid or gr.gr_name != pw.pw_name:
            return False
        if any(member != pw.pw_name for member in gr.gr_mem):
            return False
        if any(entry.pw_uid != uid and entry.pw_gid == gid for entry in pwd.getpwall()):
            return False
    except (KeyError, OSError):
        return False
    return True


def _is_safe_manifest_dir(fd: int, info: os.stat_result) -> bool:
    if info.st_uid != os.getuid() or info.st_mode & 0o002:
        return False
    if info.st_mode & 0o020:
        return _is_private_user_group(info.st_uid, info.st_gid) and not _has_posix_acl(fd)
    return True


@contextmanager
def _manifest_dir(root: Path, browser: str, *, create: bool) -> Iterator[int]:
    """Fijar cada directorio desde XDG sin seguir enlaces ni crear perfiles."""
    flags = os.O_DIRECTORY | os.O_NOFOLLOW | os.O_RDONLY
    parts = CHROMIUM_MANIFEST_DIRS[browser]
    fd = os.open(root, flags)
    try:
        for part in (*parts, None):
            info = os.fstat(fd)
            if not _is_safe_manifest_dir(fd, info):
                raise ValueError("Directorio de manifiestos inseguro.")
            if part is None:
                break
            if create and part == parts[-1]:
                try:
                    os.mkdir(part, mode=0o700, dir_fd=fd)
                except FileExistsError:
                    pass
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield fd
    finally:
        os.close(fd)


def _manifest(host: str, origins: list[str]) -> bytes:
    payload = {
        "name": HOST_NAME,
        "description": "Host local oficial de Algora Desktop para Algora Judge Bridge.",
        "path": host,
        "type": "stdio",
        "allowed_origins": origins,
    }
    return (json.dumps(payload, indent=2, sort_keys=True) + "\n").encode("utf-8")


def _owned_manifest(directory: int, host: str) -> bytes:
    """Reconocer exactamente el formato emitido, incluso si ya no existe el host."""
    flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
    with os.fdopen(os.open(MANIFEST_FILENAME, flags, dir_fd=directory), "rb") as stream:
        info = os.fstat(stream.fileno())
        if (not stat.S_ISREG(info.st_mode) or info.st_uid != os.getuid() or info.st_nlink != 1
                or info.st_mode & 0o077 or info.st_size > 8192):
            raise ValueError("Manifiesto no privado o inseguro.")
        raw = stream.read(8193)
        parsed = json.loads(raw.decode("utf-8"))
        origins = parsed.get("allowed_origins") if isinstance(parsed, dict) else None
        if (not isinstance(origins, list) or not origins
                or not all(isinstance(s, str) and re.fullmatch("chrome-extension://[a-p]{32}/", s) for s in origins)
                or raw != _manifest(host, origins)
                or not os.path.samestat(info, os.stat(MANIFEST_FILENAME, dir_fd=directory, follow_symlinks=False))):
            raise ValueError("Manifiesto ajeno o modificado.")
        return raw


def _publish(directory: int, host: str, data: bytes) -> None:
    tmp = ".algora-nm-" + secrets.token_hex(16)
    fd = os.open(tmp, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600, dir_fd=directory)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        try:
            previous = _owned_manifest(directory, host)
        except FileNotFoundError:
            # Publicar sin sobrescribir un destino que aparezca durante la instalación.
            os.link(tmp, MANIFEST_FILENAME, src_dir_fd=directory, dst_dir_fd=directory)
        else:
            if previous != data:
                os.replace(tmp, MANIFEST_FILENAME, src_dir_fd=directory, dst_dir_fd=directory)
    finally:
        try:
            os.unlink(tmp, dir_fd=directory)
        except FileNotFoundError:
            pass


def install_manifests(host_binary, extension_ids, *, browsers=None, config_home=None):
    """Instalar únicamente para un navegador explícito con directorio de usuario existente."""
    host = _validate_host_binary(host_binary)
    ids = _validate_extension_ids(extension_ids)
    if not browsers or len(browsers) != 1 or browsers[0] not in CHROMIUM_MANIFEST_DIRS:
        raise ValueError("Se requiere un único navegador aprobado.")
    browser = browsers[0]
    root = Path(config_home) if config_home is not None else _default_config_home()
    data = _manifest(host, [f"chrome-extension://{ext_id}/" for ext_id in ids])
    try:
        with _manifest_dir(root, browser, create=True) as directory:
            _publish(directory, host, data)
    except FileNotFoundError:
        return []
    except (NotADirectoryError, RecursionError) as error:
        raise ValueError("Ruta o manifiesto de Native Messaging inseguro.") from error
    return [root.joinpath(*CHROMIUM_MANIFEST_DIRS[browser], MANIFEST_FILENAME)]


def remove_manifests(*, host_binary, browsers=None, config_home=None):
    """Retirar solo los manifiestos de esta instalación, sin seguir enlaces."""
    root = Path(config_home) if config_home is not None else _default_config_home()
    removed = []
    failure = None
    for browser in CHROMIUM_MANIFEST_DIRS if browsers is None else browsers:
        if browser not in CHROMIUM_MANIFEST_DIRS:
            raise ValueError("Navegador no admitido para Native Messaging.")
        try:
            with _manifest_dir(root, browser, create=False) as directory:
                _owned_manifest(directory, str(host_binary))
                try:
                    os.unlink(MANIFEST_FILENAME, dir_fd=directory)
                except OSError as error:
                    failure = error
                    continue
                removed.append(root.joinpath(*CHROMIUM_MANIFEST_DIRS[browser], MANIFEST_FILENAME))
        except (OSError, ValueError, RecursionError):
            continue
    if failure:
        raise failure
    return removed
