"""Instalador y desinstalador seguro del manifiesto Native Messaging de Algora Judge Bridge."""
import json
import os
from pathlib import Path
import re
import stat
import tempfile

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
    path = Path(host_binary)
    if not path.is_absolute():
        raise ValueError("La ruta del host nativo debe ser absoluta.")
    if ".." in path.parts or "." in path.parts:
        raise ValueError("La ruta del host nativo no admite segmentos relativos.")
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


def _manifest_targets(browsers=None, config_home=None, *, only_existing_parent=True):
    root = Path(config_home) if config_home is not None else _default_config_home()
    selected = list(browsers) if browsers is not None else list(CHROMIUM_MANIFEST_DIRS.keys())
    targets = []
    for name in selected:
        if name not in CHROMIUM_MANIFEST_DIRS:
            raise ValueError(f"Navegador no admitido para Native Messaging: {name}")
        rel = CHROMIUM_MANIFEST_DIRS[name]
        parent_browser_dir = root.joinpath(*rel[:-1])
        if only_existing_parent and not parent_browser_dir.is_dir():
            continue
        targets.append((name, root.joinpath(*rel) / MANIFEST_FILENAME))
    return targets


def _write_private_json(target, payload):
    host_dir = target.parent
    if host_dir.is_symlink():
        raise ValueError(f"Directorio de manifiestos inseguro (symlink): {host_dir}")
    host_dir.mkdir(parents=True, exist_ok=True)
    if os.path.lexists(target) and target.is_symlink():
        raise ValueError(f"Manifiesto destino inseguro (symlink): {target}")
    data = (json.dumps(payload, indent=2, sort_keys=True) + "\n").encode("utf-8")
    fd, tmp_name = tempfile.mkstemp(prefix=".algora-nm-", dir=host_dir)
    tmp_path = Path(tmp_name)
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, "wb") as stream:
            fd = -1
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(tmp_path, target)
    except Exception:
        if fd >= 0:
            os.close(fd)
        tmp_path.unlink(missing_ok=True)
        raise


def install_manifests(host_binary, extension_ids, *, browsers=None, config_home=None):
    """Instala `es.algora.judge_bridge.json` (0600) exclusivamente para rutas de usuario."""
    validated_bin = _validate_host_binary(host_binary)
    validated_ids = _validate_extension_ids(extension_ids)
    payload = {
        "name": HOST_NAME,
        "description": "Host local oficial de Algora Desktop para Algora Judge Bridge.",
        "path": validated_bin,
        "type": "stdio",
        "allowed_origins": [f"chrome-extension://{ext_id}/" for ext_id in validated_ids],
    }
    only_existing = browsers is None
    written = []
    for _name, target in _manifest_targets(browsers=browsers, config_home=config_home, only_existing_parent=only_existing):
        _write_private_json(target, payload)
        written.append(target)
    return written


def remove_manifests(*, browsers=None, config_home=None):
    """Elimina únicamente manifiestos propios no simbólicos con name == es.algora.judge_bridge."""
    removed = []
    for _name, target in _manifest_targets(browsers=browsers, config_home=config_home, only_existing_parent=False):
        if not os.path.lexists(target):
            continue
        if target.is_symlink() or not target.is_file():
            continue
        try:
            info = target.lstat()
            if info.st_uid != os.getuid():
                continue
            parsed = json.loads(target.read_text(encoding="utf-8"))
            if isinstance(parsed, dict) and parsed.get("name") == HOST_NAME:
                target.unlink()
                removed.append(target)
        except (OSError, ValueError):
            continue
    return removed
