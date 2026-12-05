"""Comprobación real con entradas sintéticas y los límites de producción."""

import os
import subprocess
import sys
import tempfile
import threading
import uuid
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "runner"))
from server import Job, Sandbox  # noqa: E402


def verify(sandbox):
    sandbox.verify()
    if set(sandbox.profiles) != {"JAVA", "C", "CPP"}:
        raise RuntimeError("Algún perfil no pudo compilar y ejecutar su muestra.")

    # Sonda de solo lectura: compara namespaces y observa los permisos del montaje.
    code = b"""
#include <sys/stat.h>
#include <sys/statvfs.h>
#include <stdlib.h>
#include <stdio.h>
#include <unistd.h>
int main(void) {
    struct stat ns;
    struct statvfs inputs;
    if (stat("/proc/self/ns/net", &ns) || statvfs("/inputs", &inputs)) return 1;
    if (!(inputs.f_flag & ST_RDONLY) || getenv("ALGORA_TEST_MARKER")) return 2;
    if (access("/home", F_OK) == 0) return 3;
    printf("%lu\\n", (unsigned long) ns.st_ino);
    return 0;
}
"""
    os.environ["ALGORA_TEST_MARKER"] = "synthetic"
    result = sandbox.run(uuid.uuid4(), Job(), "C", code, b"")
    if result["outcome"] != "OK" or int(result["stdout"]) == os.stat("/proc/self/ns/net").st_ino:
        raise RuntimeError("Falló la comprobación de entorno, montaje o namespace de red.")

    cases = {
        "COMPILE_ERROR": "esto no es C",
        "RUNTIME_ERROR": "int main(void){return 1;}",
        "TIME_LIMIT": "int main(void){for(;;){} }",
        "OUTPUT_LIMIT": '#include <stdio.h>\nint main(void){for(;;)puts("prueba");}',
        "CANCELED": "#include <unistd.h>\nint main(void){if(fork()<0)return 1; for(;;)pause();}",
    }
    for expected, code in cases.items():
        job = Job()
        cancel = threading.Timer(1, job.cancel.set)
        if expected == "CANCELED":
            cancel.start()
        try:
            identifier = uuid.uuid4()
            result = sandbox.run(identifier, job, "C", code.encode(), b"")
        finally:
            cancel.cancel()
        if result["outcome"] != expected:
            raise RuntimeError(f"{expected}: observado {result['outcome']}")
        if expected == "CANCELED":
            state = subprocess.run(
                ["systemctl", "--user", "is-active", f"retolab-job-{identifier}.service"],
                capture_output=True, text=True, timeout=3, check=False,
            )
            if state.stdout.strip() not in {"inactive", "unknown"}:
                raise RuntimeError(f"No se confirmó la retirada de la unidad: {state.stdout} {state.stderr}")
    if any(sandbox.runtime.iterdir()):
        raise RuntimeError("Quedan temporales de las muestras.")
    print("Java, C, C++, diagnósticos, tiempo, salida, cancelación y temporales: OK")


if __name__ == "__main__":
    runtime = os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")
    os.environ.setdefault("DBUS_SESSION_BUS_ADDRESS", f"unix:path={runtime}/bus")
    with tempfile.TemporaryDirectory(prefix="algora-verificacion-") as directory:
        os.environ["XDG_RUNTIME_DIR"] = directory
        sandbox = Sandbox()
        os.environ["XDG_RUNTIME_DIR"] = runtime
        verify(sandbox)
