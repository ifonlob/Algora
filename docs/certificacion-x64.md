# Algora 1.1.0: certificación obligatoria x64

La publicación requiere **las siete filas** completas y autorización expresa.
Un resultado verde del lanzador, un contenedor o el éxito de un invitado Debian
no acredita otro anfitrión. Las menciones de otras arquitecturas en la
documentación histórica no amplían esta campaña.

## Identidad y criterios

Código de producto `f093ca7b624f6e36f3ac1bbffdd2e696d53a579c` (#107).
Arnés de VM `c0cc5ce` (#111); arnés de instalación nativa `d1cf1e6` (#112).
[Paquetes x64](https://github.com/ifonlob/Algora/actions/runs/51092198501/artifacts/17561063312)
con SHA-256 del archivo de artefactos `8420d76d29be0360ca9202c249919cec2f0669662f7eecc5897286ffc3536295`.
Descargar mientras esté disponible; conservar una copia local. Si se reconstruye,
verificar la identidad de todos los archivos antes de trasladar resultados.

```text
64541104846ad56ed07b8cf231cc4f78d0935e16393c0fafdef96a899723e48c  algora-1.1.0-rc.72-linux-x86_64.zip
907686fd8777233c6e428b596a132e4b851d9b2c5bd0d9b311d63c0edb261fcf  algora-1.1.0-rc.72-windows-x64.zip
426b09e12d3bf01c337c44f884e1b29cba9781f4c31a485de3969bc8a25b10ff  algora.tar.gz (ambos ZIP)
ec21b1a39b5595cc8ad72d5f386a2b0e2383c9eee2e6e84864de30e178c265f5  algora-1.1.0-rc.61-linux-x86_64.zip
9f115775d776cee4dce4cbd927b32b464c74539e5d103a439f2575e3de3650ee  algora-1.1.0-rc.61-windows-x64.zip
51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9  algora-1.0.0.tar.gz
```

El ZIP lanza Debian 13 dedicado: en Linux usa Lima 2.3.1, QEMU, firmware
UEFI, SSH, `curl`, `tar` y `/dev/kvm` accesible; en Windows usa WSL 2 y
systemd. Una VM Linux que actúa de anfitrión de Lima necesita KVM anidado.
El tarball nativo ejecuta el backend, el runner y el editor sobre el kernel y
las bibliotecas del sistema probado; solo PostgreSQL está en Docker. El ABI
multiarch de Debian/Ubuntu no se presupone para Fedora o Arch: probar ahí el
ZIP portable, sin exponer directorios adicionales del anfitrión a Bubblewrap.

### Matriz de ejecución

| Sistema x64 | Vía | Evidencia y límite |
|---|---|---|
| Ubuntu 24.04 LTS | ZIP, KVM | [#111](https://github.com/ifonlob/Algora/actions/runs/51092198501); no inferir instalación limpia del candidato a partir de una actualización |
| Ubuntu 25.10 | Tarball nativo | Kernel 6.17.0-41-generic, sistema físico sin KVM. No acredita la ruta Lima |
| Debian 13 | Tarball nativo | [#112](https://github.com/ifonlob/Algora/actions/runs/51093362160/job/157768945060), QEMU independiente, sin reutilizar el servicio del ZIP |
| Fedora 44 | ZIP | [VM de anfitrión](https://github.com/ifonlob/Algora/actions/runs/51093362160/job/157768945483), requiere virtualización anidada |
| Arch Linux | ZIP | [Imagen 20261215.640028](https://github.com/ifonlob/Algora/actions/runs/51093362160/job/157768944548), requiere virtualización anidada |
| Pop!_OS | ZIP | Pendiente de anfitrión dedicado; registrar versión real, no extrapolar desde Ubuntu |
| Windows 11 | ZIP, WSL 2 | Pendiente de máquina x64 con virtualización y reinicio del propio Windows. [Los runners Windows estándar x64 son Server](https://github.com/actions/runner-images#available-images) |

Conservar SO, arquitectura, kernel, versiones de herramientas, SHA del arnés,
ZIP y tarball, códigos de salida, registros de terminal y JSON de cada suite.
Exigir los tres perfiles y ejecución, navegación, completado, diagnósticos,
Quick Fixes, refactorización, depuración 22/22, R-101–103, AC, una observación
por confirmación, BKT/Elo y persistencia. El formulario del juez externo se
intercepta en Playwright; no se envían soluciones. No incorporar datos reales.
No aceptar omisiones ni HTTP 503. Distinguir resultados literales y los
cuatro mensajes GCC 14/15 autorizados; no cambiar el corpus para que pase.

## Procedimiento en máquina o cuenta nueva y desechable

Desde la raíz del arnés, Python 3.12+, Node 24, GitHub CLI o descarga manual
por ID. Deben estar libres `127.0.0.1:18741`, `~/.algora` y el nombre de
distribución `Algora-Debian-1`. Conservar los dos directorios `entrega` y
`origen` tal como salen del artefacto.

```text
gh run download 51092198501 -n paquetes-x64
gh release download v1.0.0 -p algora-1.0.0.tar.gz
npm --prefix frontend ci --no-fund --no-audit
node frontend/node_modules/@playwright/test/cli.js install chromium
python scripts/ci/candidate.py vm --disposable --frozen --legacy algora-1.0.0.tar.gz --reports evidencia-limpia
```

En **otra cuenta o VM nueva**, repetir la preparación y ejecutar:

```text
python scripts/ci/candidate.py vm --disposable --frozen --legacy algora-1.0.0.tar.gz --upgrade-from origen/candidatos --reports evidencia-actualizacion
```

El primer escenario instala el ZIP final desde cero. El segundo comprueba
el rollback de activación inducido y cambio rc.61 → rc.72. En ambos,
`upgrade.py --guest` toma el JAR oficial de v1.0.0 y el del ZIP, usa PostgreSQL
17 en un clúster temporal separado, prueba migración directa, restauración
JSON en base vacía y rollback al JAR anterior con `pg_restore`. Esto verifica
datos y versión antigua; **v1.0.0 no se distribuyó como ZIP portable**.
El arnés reinstala tras desinstalar y comprueba generación, borradores y
observaciones. La última desinstalación conserva la VM con datos sintéticos.

Para Windows registrar `Get-ComputerInfo`, `wsl --version`, `wsl -l -v`.
Exigir Windows 11 cliente x64, WSL versión 2, sin automontaje ni interop,
permisos de `/etc/algora.env`, identidad del puerto y rutas Unicode con espacios.
Tras el escenario, desde PowerShell y sin eludir la política de ejecución:

```powershell
Expand-Archive .\entrega\candidatos\*-windows-x64.zip '.\Algora prueba ñ'
.\scripts\ci\windows-reboot.ps1 before '.\Algora prueba ñ' .\antes.json
# Reiniciar Windows manualmente; volver al mismo directorio y usuario.
.\scripts\ci\windows-reboot.ps1 after '.\Algora prueba ñ' .\antes.json
```

El control exige un nuevo `LastBootUpTime`, la misma generación tanto por
localhost como dentro de WSL y los mismos identificadores de sesión de los AC.
Reiniciar solo la distribución no acredita esta comprobación.

Para el tarball nativo usar una máquina con Docker Compose v2, JDK 21 para el
backend, JDK 17 en `/usr/lib/jvm/java-17-openjdk-amd64`, `RETOLAB_CLANGD_HOME`
apuntando a clangd 20.1.8, GCC, G++, GDB, Bubblewrap, systemd de usuario y
cgroups v2. Extraer `algora.tar.gz` del ZIP Linux, crear junto a él `SHA256SUMS`
con la línea del tarball anterior (sin el comentario) y ejecutar:

```text
python3 scripts/ci/native_x64.py algora.tar.gz algora-1.0.0.tar.gz evidencia-nativa
python3 scripts/ci/audit_editor.py RUTA_CERT_105 evidencia-nativa/frozen
```

Usa puertos 26721–26723 y un proyecto Compose aleatorio. Primero retira los
servicios sin borrar el volumen, los recrea y verifica los datos. Solo al final
destruye el volumen de prueba. `scripts/ci/linux-host.sh` aprovisiona únicamente
VM de GitHub efímeras; no es un instalador para el equipo del usuario.
