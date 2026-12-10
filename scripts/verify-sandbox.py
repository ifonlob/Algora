"""Comprobación real con entradas sintéticas y los límites de producción."""

import http.client
import json
import os
import secrets
import select
import socket
import subprocess
import sys
import tempfile
import time
import uuid
from contextlib import ExitStack, contextmanager
from pathlib import Path

RUNNER = Path(__file__).resolve().parents[1] / "runner"
sys.path.insert(0, str(RUNNER))
from server import Job, MEMORY_MIB, Sandbox, TASK_LIMIT  # noqa: E402


def wait_for(read, seconds, description):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = read()
        if value:
            return value
        time.sleep(0.025)
    raise RuntimeError(f"No se confirmó: {description}.")


@contextmanager
def service(directory, port, token, *, crash=False):
    env = {key: os.environ[key] for key in ("PATH", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS", "RETOLAB_SANDBOX_JDK")
           if key in os.environ}
    env.update(RETOLAB_RUNNER_PORT=str(port), RETOLAB_RUNNER_TOKEN=token)
    launch = "from pathlib import Path; import sys; from server import main; sys.exit(main(Path(sys.argv[1])))"
    with subprocess.Popen([sys.executable, "-B", "-c", launch, directory], cwd=RUNNER, env=env,
                          stdout=subprocess.PIPE, text=True) as process:
        try:
            # El anuncio se emite después de bind(). Si el puerto ya se ocupó,
            # el proceso sale y nunca enviamos una petición a ese otro servicio.
            if not select.select([process.stdout], [], [], 55)[0] or (
                process.stdout.readline().strip() != f"Ejecutor privado disponible en 127.0.0.1:{port}."
            ):
                raise RuntimeError("La instancia efímera no confirmó su propio puerto.")
            yield process
        finally:
            if process.poll() is None:
                process.terminate()
            try:
                process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                process.kill()
                raise
        if process.returncode != (-9 if crash else 0):
            raise RuntimeError(f"El servicio no terminó limpiamente: {process.returncode}")


def observe_job(identifier, runtime, port, stack):
    unit = f"retolab-job-{port}-{identifier}.service"
    group = wait_for(lambda: Sandbox.accounting(unit), 5, "cgroup del trabajo propio")
    if group.name != unit or not group.resolve().is_relative_to("/sys/fs/cgroup"):
        raise RuntimeError("Ruta de cgroup inesperada.")
    if (group / "memory.max").read_text().strip() != str(MEMORY_MIB * 1024**2):
        raise RuntimeError("memory.max no coincide con el perfil.")
    if (group / "pids.max").read_text().strip() != str(TASK_LIMIT):
        raise RuntimeError("pids.max no coincide con el perfil.")

    def samples():
        result = []
        for pid in (group / "cgroup.procs").read_text().split():
            try:
                if Path(f"/proc/{pid}/comm").read_text().strip() == "solution":
                    result.append(int(pid))
            except FileNotFoundError:
                continue  # El compilador puede terminar durante la lectura.
        return result if len(result) == 2 else None

    pids = wait_for(samples, 5, "proceso de muestra y su único hijo")
    exited = select.poll()
    for pid in pids:
        fd = os.pidfd_open(pid)
        stack.callback(os.close, fd)
        exited.register(fd, select.POLLIN)
    temporary, = runtime.glob(f"job-{port}-{identifier}-*")
    if not (temporary / "solution.c").is_file():
        raise RuntimeError("No se encontró el temporal activo de la muestra.")

    def retired():
        # Los pidfd identifican procesos concretos incluso si se reutiliza el PID.
        return len(exited.poll(0)) == 2 and not group.exists() and not temporary.exists()

    def verify_retired(*, before_ready=False):
        if before_ready:
            if not retired():
                raise RuntimeError("El runner anunció disponibilidad con artefactos del intento anterior.")
        else:
            wait_for(retired, 5, "retirada de los dos procesos, el cgroup y el temporal")
        state = subprocess.run(["systemctl", "--user", "is-active", unit], capture_output=True,
                               text=True, timeout=3, check=False)
        if state.stdout.strip() not in {"inactive", "unknown"}:
            raise RuntimeError(f"No se confirmó la retirada de la unidad: {state.stdout} {state.stderr}")

    return verify_retired


def verify_restart(directory):
    with socket.socket() as reservation:
        reservation.bind(("127.0.0.1", 0))
        port = reservation.getsockname()[1]
    token = secrets.token_hex(32)
    runtime = Path(directory) / "retolab-runner"

    def call(method, identifier, status, code=None):
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
        try:
            data = None if code is None else json.dumps({"language": "C", "code": code, "stdin": ""})
            conn.request(method, f"/jobs/{identifier}", data, {"Authorization": f"Bearer {token}"})
            response = conn.getresponse()
            if response.status != status:
                raise RuntimeError(f"{method} de trabajo propio: HTTP {response.status}, esperado {status}.")
            return json.load(response)
        finally:
            conn.close()

    # Dos procesos dormidos y acotados, sin presión de memoria ni de tareas.
    sample = "#include <unistd.h>\nint main(void){if(fork()<0)return 1; sleep(4); return 0;}"
    with ExitStack() as stack:
        with service(directory, port, token):
            canceled = uuid.uuid4()
            call("POST", canceled, 202, sample)
            verify_retired = observe_job(canceled, runtime, port, stack)
            call("DELETE", canceled, 200)
            result = wait_for(lambda: call("GET", canceled, 200)["result"], 5, "cancelación por HTTP")
            if result["outcome"] != "CANCELED":
                raise RuntimeError(f"Cancelación: observado {result['outcome']}")
            verify_retired()

            interrupted = uuid.uuid4()
            call("POST", interrupted, 202, sample)
            verify_retired = observe_job(interrupted, runtime, port, stack)
        verify_retired()
    interrupted = uuid.uuid4()
    with ExitStack() as stack, tempfile.TemporaryDirectory(prefix=f"job-0-{interrupted}-", dir=runtime) as unrelated:
        with service(directory, port, token, crash=True) as process:
            call("POST", interrupted, 202, sample)
            verify_retired = observe_job(interrupted, runtime, port, stack)
            process.kill()
            process.wait(timeout=5)
        with service(directory, port, token):
            verify_retired(before_ready=True)
            call("GET", interrupted, 404)
            if not Path(unrelated).is_dir():
                raise RuntimeError("La recuperación retiró un temporal ajeno al puerto.")
            fresh = uuid.uuid4()
            call("POST", fresh, 202, '#include <stdio.h>\nint main(void){puts("nuevo");}')
            result = wait_for(lambda: call("GET", fresh, 200)["result"], 12, "muestra tras el reinicio")
            if result["outcome"] != "OK" or result["stdout"] != "nuevo\n":
                raise RuntimeError("La instancia reiniciada no completó la muestra.")
    if any(runtime.glob(f"job-{port}-*")):
        raise RuntimeError("Quedan temporales tras reiniciar la instancia efímera.")
    print(f"memory.max={MEMORY_MIB * 1024**2}, pids.max={TASK_LIMIT}; "
          "cancelación, descendientes y limpieza tras SIGTERM y SIGKILL: OK")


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
        "TIME_LIMIT": "#include <unistd.h>\nint main(void){sleep(4);}",
        "OUTPUT_LIMIT": '#include <stdio.h>\nint main(void){for(;;)puts("prueba");}',
    }
    for expected, code in cases.items():
        result = sandbox.run(uuid.uuid4(), Job(), "C", code.encode(), b"")
        if result["outcome"] != expected:
            raise RuntimeError(f"{expected}: observado {result['outcome']}")
    if any(sandbox.runtime.iterdir()):
        raise RuntimeError("Quedan temporales de las muestras.")
    print("Java, C, C++, diagnósticos, tiempo, salida y temporales: OK")


if __name__ == "__main__":
    runtime = os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")
    os.environ.setdefault("XDG_RUNTIME_DIR", runtime)
    os.environ.setdefault("DBUS_SESSION_BUS_ADDRESS", f"unix:path={runtime}/bus")
    with tempfile.TemporaryDirectory(prefix="algora-verificacion-") as directory:
        verify(Sandbox(Path(directory)))
        verify_restart(directory)
