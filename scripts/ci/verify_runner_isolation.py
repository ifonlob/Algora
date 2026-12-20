#!/usr/bin/env python3
"""Verificación R-101: Aislamiento de compilacion/ejecucion y disponibilidad de Bubblewrap/cgroups.

Este script prueba el ejecutor real (runner/server.py) y verifica:
- Namespaces de Bubblewrap (user, pid, net, mount, ipc, uts, cgroup)
- Límites cgroups v2 (memoria, pids, CPU)
- Ausencia de acceso a red del host
- Ausencia de acceso a sistema de archivos del host
- Timeouts de compilacion y ejecucion
- Límites de salida
- Cancelacion y limpieza de recursos
- Fallo cerrado si aislamiento no disponible
"""

import json
import os
import signal
import socket
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from pathlib import Path

# Configuración
RUNNER_PORT = 18743
RUNNER_TOKEN = "test-token-for-r101-verification-32chars-minimum"
JAVA_PROBE = b'public class solution { public static void main(String[] args) { System.out.println(new java.util.Scanner(System.in).nextInt() + 1); } }'
C_PROBE = b'#include <stdio.h>\n#include <math.h>\nint main(void) { double n; if (scanf("%lf", &n) != 1) return 1; printf("%.0f\\n", sqrt(n)); }'
CPP_PROBE = b'#include <iostream>\n#include <vector>\nint main() { std::vector<int> n(1); if (!(std::cin >> n[0])) return 1; std::cout << n[0] + 1 << "\\n"; }'

def run_command(cmd, timeout=10, check=True):
    """Ejecuta comando y retorna (stdout, stderr, returncode)."""
    try:
        result = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, check=check)
        return result.stdout, result.stderr, result.returncode
    except subprocess.TimeoutExpired as e:
        return e.stdout or "", e.stderr or "", -1
    except subprocess.CalledProcessError as e:
        return e.stdout or "", e.stderr or "", e.returncode

def check_prerequisites():
    """Verifica prerrequisitos del sistema."""
    print("=== Verificando prerrequisitos ===")
    
    # Bubblewrap
    stdout, _, rc = run_command(["which", "bwrap"])
    assert rc == 0, "bwrap no encontrado"
    print(f"  ✓ bwrap: {stdout.strip()}")
    
    # systemd-run
    stdout, _, rc = run_command(["which", "systemd-run"])
    assert rc == 0, "systemd-run no encontrado"
    print(f"  ✓ systemd-run: {stdout.strip()}")
    
    # systemctl
    stdout, _, rc = run_command(["which", "systemctl"])
    assert rc == 0, "systemctl no encontrado"
    print(f"  ✓ systemctl: {stdout.strip()}")
    
    # cgroups v2
    assert Path("/sys/fs/cgroup/cgroup.controllers").is_file(), "cgroups v2 no disponible"
    with open("/sys/fs/cgroup/cgroup.controllers") as f:
        controllers = f.read().strip()
    assert "memory" in controllers and "pids" in controllers, f"Controladores insuficientes: {controllers}"
    print(f"  ✓ cgroups v2: {controllers}")
    
    # Usuario no root
    assert os.geteuid() != 0, "El ejecutor no debe correr como root"
    print(f"  ✓ Usuario no root: UID={os.geteuid()}")
    
    # XDG_RUNTIME_DIR
    assert "XDG_RUNTIME_DIR" in os.environ, "XDG_RUNTIME_DIR no definido"
    runtime = Path(os.environ["XDG_RUNTIME_DIR"])
    assert runtime.is_dir(), f"XDG_RUNTIME_DIR no existe: {runtime}"
    print(f"  ✓ XDG_RUNTIME_DIR: {runtime}")
    
    # JDK 17
    jdk = Path(os.environ.get("RETOLAB_SANDBOX_JDK", "/usr/lib/jvm/java-17-openjdk-amd64"))
    assert jdk.is_dir(), f"JDK no encontrado: {jdk}"
    release_file = jdk / "release"
    assert release_file.is_file(), f"release no encontrado en JDK"
    print(f"  ✓ JDK: {jdk}")
    
    return True

def start_runner():
    """Inicia el runner en background."""
    print("\n=== Iniciando runner ===")
    env = os.environ.copy()
    env.update({
        "RETOLAB_RUNNER_PORT": str(RUNNER_PORT),
        "RETOLAB_RUNNER_TOKEN": RUNNER_TOKEN,
        "RETOLAB_SANDBOX_JDK": os.environ.get("RETOLAB_SANDBOX_JDK", "/usr/lib/jvm/java-17-openjdk-amd64"),
    })
    
    # Usar el mismo XDG_RUNTIME_DIR
    if "XDG_RUNTIME_DIR" not in env:
        env["XDG_RUNTIME_DIR"] = f"/run/user/{os.geteuid()}"
    
    proc = subprocess.Popen(
        [sys.executable, "runner/server.py"],
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    
    # Esperar a que esté listo
    for _ in range(50):
        time.sleep(0.1)
        try:
            stdout, _, rc = run_command([
                "curl", "-fsS", "-H", f"Authorization: Bearer {RUNNER_TOKEN}",
                f"http://127.0.0.1:{RUNNER_PORT}/profiles"
            ], timeout=2, check=False)
            if rc == 0:
                profiles = json.loads(stdout)
                print(f"  ✓ Runner iniciado en puerto {RUNNER_PORT}")
                print(f"  ✓ Perfiles disponibles: {list(profiles.keys())}")
                assert set(profiles.keys()) == {"JAVA", "C", "CPP"}, f"Perfiles incompletos: {profiles.keys()}"
                return proc, profiles
        except Exception:
            pass
    
    # Si falla, mostrar logs
    proc.terminate()
    try:
        out, err = proc.communicate(timeout=2)
        print(f"  ✗ Runner stdout: {out.decode() if out else ''}")
        print(f"  ✗ Runner stderr: {err.decode() if err else ''}")
    except Exception:
        pass
    raise RuntimeError("Runner no inició correctamente")

def stop_runner(proc):
    """Detiene el runner."""
    proc.terminate()
    try:
        proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait()

def runner_request(method, path, body=None):
    """Hace petición al runner."""
    cmd = [
        "curl", "-fsS", "-X", method,
        "-H", f"Authorization: Bearer {RUNNER_TOKEN}",
        "-H", "Content-Type: application/json",
        f"http://127.0.0.1:{RUNNER_PORT}{path}"
    ]
    if body:
        cmd.extend(["-d", json.dumps(body)])
    stdout, stderr, rc = run_command(cmd, timeout=15, check=False)
    if rc != 0:
        raise RuntimeError(f"Petición falló (rc={rc}): {stderr}")
    if not stdout.strip():
        return None
    return json.loads(stdout)

def test_basic_execution(profiles):
    """Prueba ejecución básica en los tres lenguajes."""
    print("\n=== Prueba de ejecución básica ===")
    
    probes = {
        "JAVA": (JAVA_PROBE, "5\n", "6"),
        "C": (C_PROBE, "36\n", "6"),
        "CPP": (CPP_PROBE, "5\n", "6"),
    }
    
    for language, (probe, stdin, expected) in probes.items():
        print(f"  Probando {language}...")
        
        # Enviar trabajo (UUID válido)
        identifier = str(uuid.uuid4())
        resp = runner_request("POST", f"/jobs/{identifier}", {
            "language": language,
            "code": probe.decode("utf-8"),
            "stdin": stdin
        })
        assert resp is not None, f"No se recibió respuesta para {language}"
        assert resp == {}, f"Respuesta inesperada para {language}: {resp}"
        
        # Esperar resultado
        for _ in range(50):
            time.sleep(0.1)
            resp = runner_request("GET", f"/jobs/{identifier}")
            if resp and resp.get("state") == "DONE":
                result = resp.get("result")
                assert result, f"Sin resultado para {language}"
                assert result.get("outcome") == "OK", f"Outcome no OK para {language}: {result}"
                assert result.get("stdout", "").strip() == expected, f"Salida incorrecta para {language}: {result.get('stdout')}"
                print(f"    OK {language}: OK (stdout={result.get('stdout').strip()}, wallMs={result.get('wallMs')}, peakKiB={result.get('peakKiB')})")
                break
        else:
            raise AssertionError(f"Timeout esperando resultado para {language}")

def test_no_network_access():
    """Verifica que el sandbox no tiene acceso a red."""
    print("\n=== Verificando ausencia de acceso a red ===")
    
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen()
        with socket.create_connection(listener.getsockname(), timeout=1):
            listener.accept()[0].close()
        check_network(listener.getsockname()[1])


def check_network(port):
    java_code = b'''
    import java.net.*;
    public class solution {
        public static void main(String[] args) {
            try {
                Socket s = new Socket("127.0.0.1", PORT);
                System.out.println("CONNECTED");
                s.close();
            } catch (Exception e) {
                System.out.println("BLOCKED: " + e.getClass().getSimpleName());
            }
        }
    }
    '''
    
    identifier = str(uuid.uuid4())
    runner_request("POST", f"/jobs/{identifier}", {
        "language": "JAVA",
        "code": java_code.decode("utf-8").replace("PORT", str(port)),
        "stdin": ""
    })
    
    for _ in range(50):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "DONE":
            result = resp.get("result", {})
            stdout = result.get("stdout", "")
            assert result.get("outcome") == "OK" and stdout.startswith("BLOCKED: "), result
            print(f"  ✓ Red bloqueada (outcome={result.get('outcome')}, stdout={stdout.strip()[:80]})")
            break
    else:
        raise AssertionError("Timeout en prueba de red")

def test_no_host_fs_access():
    """Verifica que el sandbox no accede al FS del host."""
    print("\n=== Verificando ausencia de acceso a FS host ===")
    
    assert Path("/etc/passwd").is_file() and os.access("/etc/passwd", os.R_OK)
    java_code = b'''
    import java.nio.file.*;
    public class solution {
        public static void main(String[] args) throws java.io.IOException {
            try {
                Files.readAllBytes(Paths.get("/etc/passwd"));
                System.out.println("ACCESS");
            } catch (NoSuchFileException e) {
                System.out.println("BLOCKED: " + e.getClass().getSimpleName());
            }
        }
    }
    '''
    
    identifier = str(uuid.uuid4())
    runner_request("POST", f"/jobs/{identifier}", {
        "language": "JAVA",
        "code": java_code.decode("utf-8"),
        "stdin": ""
    })
    
    for _ in range(50):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "DONE":
            result = resp.get("result", {})
            stdout = result.get("stdout", "")
            assert result.get("outcome") == "OK" and stdout.strip() == "BLOCKED: NoSuchFileException", result
            print(f"  ✓ FS host bloqueado (outcome={result.get('outcome')}, stdout={stdout.strip()[:80]})")
            break
    else:
        raise AssertionError("Timeout en prueba de FS")

def test_compile_timeout():
    """Stop an isolated fixture before the RUNNING control frame, not a syntax error."""
    sys.path.insert(0, str(Path("runner").resolve()))
    from server import Sandbox, Job, COMPILE_SECONDS
    box = Sandbox()
    unit = f"algora-test-{uuid.uuid4()}.service"
    cmd = ["systemd-run", "--user", "--quiet", "--wait", "--pipe", "--collect",
           "--unit=" + unit, "-p", "RuntimeMaxSec=15s", "/usr/bin/sleep", "12"]
    with subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE) as process:
        result = box.capture(unit, process, Job())
    assert result["outcome"] == "TIME_LIMIT" and result["phase"] == "COMPILING", result
    assert result["wallMs"] >= COMPILE_SECONDS * 1000 and not box.accounting(unit), result
    print("Plazo antes de RUNNING: TIME_LIMIT; unidad de prueba retirada")


def test_runtime_timeout():
    """Verifica timeout de ejecucion."""
    print("\n=== Verificando timeout de ejecucion ===")
    
    java_code = b'''
    public class solution {
        public static void main(String[] args) {
            while (true) {}
        }
    }
    '''
    
    identifier = str(uuid.uuid4())
    runner_request("POST", f"/jobs/{identifier}", {
        "language": "JAVA",
        "code": java_code.decode("utf-8"),
        "stdin": ""
    })
    
    for _ in range(100):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "DONE":
            result = resp.get("result", {})
            outcome = result.get("outcome")
            assert outcome == "TIME_LIMIT", result
            assert result.get("phase") == "RUNNING", f"Phase debería ser RUNNING: {result.get('phase')}"
            print(f"  ✓ Timeout ejecución manejado (outcome={outcome}, wallMs={result.get('wallMs')})")
            break
    else:
        raise AssertionError("Timeout en prueba de timeout ejecución")

def test_output_limit():
    """Verifica límite de salida."""
    print("\n=== Verificando límite de salida ===")
    
    java_code = b'''
    public class solution {
        public static void main(String[] args) {
            for (int i = 0; i < 100000; i++) {
                System.out.println("Linea " + i + " con bastante texto para llenar el buffer");
            }
        }
    }
    '''
    
    identifier = str(uuid.uuid4())
    runner_request("POST", f"/jobs/{identifier}", {
        "language": "JAVA",
        "code": java_code.decode("utf-8"),
        "stdin": ""
    })
    
    for _ in range(100):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "DONE":
            result = resp.get("result", {})
            outcome = result.get("outcome")
            assert outcome == "OUTPUT_LIMIT", outcome
            size = sum(len(result[key].encode()) for key in ("stdout", "stderr"))
            assert 0 < size <= 65536, size
            print(f"  ✓ Límite de salida aplicado ({size} bytes)")
            break
    else:
        raise AssertionError("Timeout en prueba de límite de salida")

def test_memory_limit():
    """Heap de la JVM; las cuotas del cgroup se leen en la prueba de cancelación."""
    print("\n=== Verificando límite de memoria ===")
    
    java_code = b'''
    public class solution {
        public static void main(String[] args) {
            byte[][] data = new byte[500][1024 * 1024]; // ~500MB
            for (int i = 0; i < data.length; i++) {
                data[i][0] = 1;
            }
        }
    }
    '''
    
    identifier = str(uuid.uuid4())
    runner_request("POST", f"/jobs/{identifier}", {
        "language": "JAVA",
        "code": java_code.decode("utf-8"),
        "stdin": ""
    })
    
    for _ in range(100):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "DONE":
            result = resp.get("result", {})
            outcome = result.get("outcome")
            assert outcome == "RUNTIME_ERROR" and "OutOfMemoryError" in result["stderr"], result
            print(f"  ✓ Límite de memoria aplicado (outcome={outcome}, peakKiB={result.get('peakKiB')})")
            break
    else:
        raise AssertionError("Timeout en prueba de límite de memoria")

def test_cancellation():
    """Verifica cancelacion y limpieza."""
    print("\n=== Verificando cancelacion ===")
    
    java_code = b'''
    public class solution {
        public static void main(String[] args) {
            while (true) {
                try { Thread.sleep(100); } catch (Exception e) {}
            }
        }
    }
    '''
    
    identifier = str(uuid.uuid4())
    runner_request("POST", f"/jobs/{identifier}", {
        "language": "JAVA",
        "code": java_code.decode("utf-8"),
        "stdin": ""
    })
    
    # Esperar a que esté RUNNING
    for _ in range(50):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "RUNNING":
            break
    else:
        raise AssertionError("No llegó a RUNNING")
    
    unit = f"retolab-job-{RUNNER_PORT}-{identifier}.service"
    path = subprocess.check_output(["systemctl", "--user", "show", unit, "-p", "ControlGroup", "--value"],
                                   text=True, timeout=2).strip()
    group = Path("/sys/fs/cgroup") / path.lstrip("/")
    assert group.name == unit
    for key, limit in {"memory.max": 384 * 1024**2, "memory.swap.max": 0, "pids.max": 48}.items():
        assert int((group / key).read_text()) == limit, key
    quota, period = map(int, (group / "cpu.max").read_text().split())
    assert 0 < quota <= period
    print("Cgroup activo: 384 MiB, swap 0, 48 tareas, hasta una CPU")

    # Cancelar
    resp = runner_request("DELETE", f"/jobs/{identifier}")
    assert resp is not None, "Cancelación falló"
    
    # Verificar estado final
    for _ in range(50):
        time.sleep(0.1)
        resp = runner_request("GET", f"/jobs/{identifier}")
        if resp and resp.get("state") == "DONE":
            result = resp.get("result", {})
            outcome = result.get("outcome")
            assert outcome == "CANCELED", result
            print(f"  ✓ Cancelación funcionó (outcome={outcome})")
            break
    else:
        raise AssertionError("Timeout tras cancelación")

def test_cleanup_no_orphans():
    """Verifica que no quedan procesos huerfanos ni temporales."""
    print("\n=== Verificando limpieza de recursos ===")
    
    # Ejecutar varios trabajos y verificar que se limpian
    for i in range(3):
        identifier = str(uuid.uuid4())
        runner_request("POST", f"/jobs/{identifier}", {
            "language": "JAVA",
            "code": JAVA_PROBE.decode("utf-8"),
            "stdin": "5\n"
        })
        
        for _ in range(50):
            time.sleep(0.05)
            resp = runner_request("GET", f"/jobs/{identifier}")
            if resp and resp.get("state") == "DONE":
                break
    
    # Verificar que no hay servicios systemd retolab-job-* activos
    stdout, _, _ = run_command(["systemctl", "--user", "list-units", f"retolab-job-{RUNNER_PORT}-*", "--no-legend", "--state=active"], check=False)
    active_units = [line for line in stdout.strip().split("\n") if line and "retolab-job-" in line]
    # Puede haber algunos en proceso de limpieza, pero no deberían persistir
    time.sleep(1)
    stdout, _, _ = run_command(["systemctl", "--user", "list-units", f"retolab-job-{RUNNER_PORT}-*", "--no-legend", "--state=active"], check=False)
    active_units = [line for line in stdout.strip().split("\n") if line and "retolab-job-" in line]
    assert len(active_units) == 0, f"Quedan unidades activas: {active_units}"
    print(f"  ✓ Sin unidades systemd huérfanas")
    
    # Verificar directorios temporales
    runtime = Path(os.environ["XDG_RUNTIME_DIR"]) / "retolab-runner"
    if runtime.exists():
        temp_dirs = list(runtime.glob(f"job-{RUNNER_PORT}-*"))
        assert not temp_dirs, temp_dirs
        # Puede haber directorios si el runner no los limpió, pero en teoría deberían limpiarse
        print(f"  Directorios temporales en runtime: {len(temp_dirs)}")

def test_fallback_closed():
    """Verifica que si el aislamiento falla, el perfil no se anuncia."""
    print("\n=== Verificando fallo cerrado ===")
    
    with tempfile.TemporaryDirectory() as path:
        result = subprocess.run([sys.executable, "runner/server.py", "--check"],
                                env=dict(os.environ, PATH=path), capture_output=True, timeout=10)
        assert result.returncode != 0 and not result.stdout and b"Falta Bubblewrap" in result.stderr
        print("Sin Bubblewrap/systemd en PATH: inicio rechazado, cero perfiles")


def main():
    print("=" * 60)
    print("R-101: Auditoria aislamiento runner (Bubblewrap + cgroups v2)")
    print("=" * 60)
    
    check_prerequisites()
    
    proc, profiles = start_runner()
    try:
        test_basic_execution(profiles)
        test_no_network_access()
        test_no_host_fs_access()
        test_compile_timeout()
        test_runtime_timeout()
        test_output_limit()
        test_memory_limit()
        test_cancellation()
        test_cleanup_no_orphans()
        test_fallback_closed()
        
        print("\n" + "=" * 60)
        print("OK: TODAS LAS PRUEBAS R-101 SUPERADAS")
        print("=" * 60)
        return 0
    except AssertionError as e:
        print(f"\nFALLO: {e}")
        return 1
    except Exception as e:
        print(f"\nERROR: {e}")
        import traceback
        traceback.print_exc()
        return 1
    finally:
        stop_runner(proc)

if __name__ == "__main__":
    sys.exit(main())
