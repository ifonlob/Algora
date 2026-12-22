# Anexo D — Seguridad del sandbox

## Modelo de aislamiento

El código no confiable se compila y ejecuta en un servicio separado (runner Python 3) con **Bubblewrap y cgroups v2**, sin red, con límites de CPU, memoria, procesos y salida. Nunca hay ejecución directa insegura desde el backend web. Si Bubblewrap/cgroups no están disponibles, la ejecución se rechaza con diagnóstico de infraestructura.

Loopback por diseño: base, web y ejecutor ligados a `127.0.0.1`, sin socket de Docker dentro de la caja de ejecución. El backend accede al runner localmente a través de `CodeRunner` con token efímero; la app HTTP no recibe permiso para iniciar procesos del estudiante ni usa la API de Docker.

## Montajes y namespaces

Cada prueba se ejecuta en una caja con:

- Montaje de solo lectura del JDK (17 o 7 según `RETOLAB_SANDBOX_JDK7`) o los componentes de GCC que requiere el perfil, las bibliotecas de la distribución, el código y la entrada.
- Espacio de trabajo y temporal en tmpfs acotados.
- Espacio de nombres de red que no comparte las interfaces del anfitrión.
- Sin montar el directorio personal, el proyecto, los sockets de administración ni la configuración de la aplicación.
- Compilación Java con `-proc:none`.

## Límites locales por prueba (verificados en Linux x86-64)

| Límite | Valor |
|---|---:|
| Cuota CPU durante el trabajo | 1 CPU |
| Compilación / ejecución, tiempo de pared | 8 s / 2,5 s |
| Plazo independiente de la caja | 13 s |
| Memoria total del cgroup, sin swap | 384 MiB |
| Heap de la JVM de ejecución | 128 MiB |
| Tareas (`TasksMax`, incluye hilos) | 48 |
| Captura de salida (stdout + stderr) | 64 KiB |

Perfiles verificados: OpenJDK 17.0.19 (`--release 7`), Azul Zulu OpenJDK 1.7.0_352 real (si `RETOLAB_SANDBOX_JDK7`), GCC 15.2 (`-std=c17`), G++ 15.2 (`-std=c++11`). El juez oficial publica OpenJDK 1.7, GCC sin versión ni estándar C publicados, `-std=c++11` para C++ y plataforma Intel de 32 bits: la cadena del perfil refleja esa distinción (verificada solo con el JDK 7 real; aproximada en el resto).

## Recuperación y ciclo de vida del runner

El servicio de usuario aplica un cgroup por trabajo y mata el grupo al cancelar o agotar el plazo. Tras una terminación abrupta, verificar o detener las unidades de systemd asociadas antes de eliminar temporales. El runner no reanuda trabajos de su memoria perdida. Los temporales privados y las unidades de systemd se identifican por puerto e intento; el proceso adquiere un bloqueo por puerto que también retiene el lanzador de la unidad hasta salir.

## Sonda real de seguridad

`s scripts/verify-sandbox.py` levanta su propio runner temporal y prueba Java, C y C++: diagnóstico de compilación, plazo, límite de salida, namespace de red separado, montajes de solo lectura y entorno sin herencia de secretos. Comprueba `memory.max` y `pids.max`, cancelación HTTP, apagado ordenado (`SIGTERM`) y recuperación tras `SIGKILL` del runner: verifica la retirada de descendientes, unidad, cgroup y temporales, y que un trabajo nuevo funcione tras reiniciar. No simula la caída del host ni agota memoria o tareas.

El workflow manual `runner.yml` ejecuta la sonda real. Si la VM no admite los controles, el resultado queda bloqueado o falla: no se desactiva Bubblewrap ni se ejecutan soluciones directamente.

## Limitaciones del aislamiento

El aislamiento de esta versión privada comparte el kernel Linux; no sustituye una máquina virtual dedicada para usar código anónimo, multiusuario o expuesto en red. Con Judge0 remoto habría que verificar en su instancia el valor de `/languages`, aislamiento, límites, autenticación y conservación antes de transmitir código.

## Navegación

[Anterior: Anexo C — API REST](api-rest.md) | [Índice: docs/README.md](../README.md) | [Siguiente: Anexo E — Copias privadas](copias.md)
