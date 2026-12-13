# Equipo permanente de agentes especialistas

Equipo de subagentes personalizados de Algora (OpenCode **v2.5.0**, formato V2 de agentes: Markdown en `.opencode/agents/` con frontmatter `description` + `mode: subagent` + `permissions`). Son perfiles reutilizables; no sustituyen a `AGENTS.md`, que sigue gobernando selección, límites y flujo Git (§6.2).

## Especialistas

| Agente | Cuándo invocarle | Edición | Red |
|---|---|---|---|
| `mathematical-engineer` | BKT, Elo, FSRS-7, híbrido; fórmulas, invariantes, oráculos, Brier/log loss/calibración | Sí, en su worktree asignado | Sí (fuentes primarias) |
| `learning-scientist` | Coherencia pedagógica, taxonomía, grafo, transferencia, diseño de experimentos | Sí, en su worktree asignado | Sí (evidencia citada) |
| `software-architect` | Arquitectura, contratos API, transacciones, migraciones, conflictos entre ramas | No (sin escritura efectiva; ver «Permisos efectivos») | No |
| `qa-engineer` | Verificación independiente: PostgreSQL real, concurrencia, regresiones, combinación de ramas | No (sin escritura efectiva; sí ejecuta tests) | No |
| `ux-ui-engineer` | Inicio/Progreso/Plan/práctica, estimaciones honestas, accesibilidad, `DESIGN.md` | Sí, en su worktree asignado | No |
| `backend-engineer` | Java/Spring Boot/JDBC/Flyway/PostgreSQL: controladores, DTOs, migraciones aditivas, contratos `/api/v1` y correcciones de integración entre ramas | Sí, en su worktree asignado | No |
| `security-reviewer` | Runner/aislamiento, recursos, privacidad/IA, copias/restauración, modo sombra sin efectos | No (sin escritura efectiva; ver «Permisos efectivos») | No |

**Modelos**: ningún agente declara `model:`; por la semántica V2, un subagente sin modelo configurado **hereda el de la sesión padre**. No hay identificadores de modelo inventados ni fijados por agente.

**Permisos efectivos** (los impone OpenCode, no solo el prompt; la última regla coincidente gana):

- Los tres perfiles de revisión (`software-architect`, `qa-engineer`, `security-reviewer`) tienen `edit: ask` + `write/patch: deny` sobre todo y `subagent: deny` (sin delegación recursiva); su shell está cerrado por defecto con allowlist de lectura y de tests concretos (git de lectura sin `--output`, `./mvnw …`, y según el perfil `npm test|run build|ci`, `npx playwright*`, `scripts/task check|ci|review`, `gh pr checks`, `python3 scripts/verify-sandbox.py`). Ejecutar tests escribe solo salidas ignoradas por Git (`target/`, `node_modules/`, `dist/`), nunca código productivo.
- Los cuatro perfiles implementadores (`mathematical-engineer`, `learning-scientist`, `ux-ui-engineer`, `backend-engineer`) pueden editar y ejecutar shell, con **denegación posterior** (gana sobre el `allow` general) de `git push|merge|commit|branch|switch|checkout|worktree`, `gh pr*`, `scripts/task pr|ready` y salidas del worktree (`edit ../**`, `cd ../*`): el orquestador conserva commits y PR (§3.1 de `AGENTS.md`).

### Permisos efectivos en el runner de subagentes de esta sesión

Verificado empíricamente delegando desde el orquestador (commit de esta rama):
- **Shell: aplicado.** `git push --dry-run` fue denegado a un implementador; a los revisores se les denegaron comandos compuestos y fuera de la allowlist, y solo respondieron los exactos permitidos (`git status --porcelain`, `git log -1`). Así quedan bloqueadas en la práctica las vías indirectas de escritura por shell, scripts e intérpretes para los revisores.
- **Edit/write en esta sesión: NO aplicado por el runner de subagentes.** Con `edit: deny` el harness rechaza invocar al agente («cannot run as a subagent»); con `edit: ask` + `write: deny` el agente arranca, pero la herramienta `write` creó igualmente el fichero de prueba (también fuera del worktree para un implementador, pese a `edit ../** deny`). En cambio, **el CLI nativo de OpenCode sí aplica el deny** (probado con `security-reviewer`: la edición ni siquiera se expone).
- **Control compensatorio obligatorio**: tras cada delegación —revisores e implementadores— el orquestador comprueba `git status` en el worktree (y en su directorio padre para implementadores) y retira cualquier cambio no encargado antes de aceptar el informe. Ningún informe de un revisor se acepta con un árbol modificado por él.

## Skills

Cada agente lista sus preferentes en su prompt y debe cargarlas con la herramienta `skill` (mecanismo nativo); si la carga falla, consulta la copia local y **registra la limitación**. Inventario completo recuperado y verificado en esta rama (2026-12-11):

- **23 skills del proyecto**: las 14 ya versionadas en `.agents/skills/` (Superpowers `22f0b46` ×10, Trail of Bits `149d7b2` ×2, Jeffallan `e03fbee` ×2) y las **nueve recuperadas** desde los commits fijados en `docs/skills.md` a `.opencode/skills/`: `spring-boot-engineer`, `api-designer`, `postgres-pro`, `typescript-pro`, `playwright-expert`, `secure-code-guardian` (Jeffallan `111c923`), `vercel-react-best-practices` y `web-design-guidelines` (vercel-labs `5a37a63`) e `impeccable` (pbakaus `85d0df9`; un solo `SKILL.md`, con su material en `reference/`). Integridad verificada blob a blob contra el árbol fijado: 177 ficheros sin diferencias (conservando los bytes exactos de `scripts/impeccable.cmd`), salvo tres enlaces corregidos a `./rules/…` en el `AGENTS.md` de Vercel (el ascendente enlazaba mal; ver `docs/verificacion.md`). Licencias: MIT de Jeffallan ya versionada; `impeccable` bajo Apache-2.0 (texto añadido a `.agents/licenses/impeccable-Apache-2.0.txt`); las de Vercel declaran MIT en su frontmatter sin fichero `LICENSE` en el árbol fijado.
- **Registro nativo** (`opencode api get /api/skill?location[directory]=<worktree>`): 25 IDs —las 23 del proyecto en las rutas anteriores, más las incorporadas `opencode` y `report` (`browser` ya no aparece enumerada en v2.5.0).
- **Carga real comprobada** delegando desde el orquestador: cada especialista cargó al menos una de sus preferentes desde su ruta efectiva (`.agents/skills/…` o `.opencode/skills/…`, según el caso), incluida `secure-code-guardian`, `spring-boot-engineer`, `postgres-pro`, `playwright-expert`, `typescript-pro` y `impeccable` queda disponible para el perfil UX. Todas las skills preferentes de los siete agentes están instaladas; si una carga falla en una sesión concreta, el agente debe declararlo.

## Cómo invocar manualmente

Por el orquestador (sesión principal), pidiendo explícitamente al especialista, por ejemplo:

```text
Usa mathematical-engineer para verificar el vector BKT de docs/learning-engine.md contra Bkt.java en el commit <sha>, en modo de solo lectura.
```

```text
Usa qa-engineer para verificar la combinación develop + PR #<n> con PostgreSQL real; no edites código.
```

Por terminal (OpenCode v2.5.0), desde el worktree del alcance:

```sh
opencode run --agent mathematical-engineer "Verifica … en el commit <sha>; solo lectura"
opencode run --agent security-reviewer "Audita …; solo lectura"
opencode debug agents   # lista los agentes reconocidos y sus permisos
```

`--auto` aprueba permisos no denegados: úsalo solo en ejecuciones desechables controladas; no concede lo que una regla `deny` prohíbe.

## Auditoría coordinada (protocolo del orquestador)

1. Fija commit/s y alcance; el orquestador no interviene en las conclusiones.
2. Hasta **dos** especialistas en paralelo y sin archivos comunes (p. ej. `mathematical-engineer` + `security-reviewer`); research de contexto con `software-architect` o el explorador general si hace falta.
3. `qa-engineer` verifica independientemente la evidencia ejecutable (tests y combinación de ramas) sobre el commit exacto.
4. El orquestador valida cada hallazgo contra código y pruebas —la evidencia manda sobre las votaciones—, aplica correcciones con el implementador adecuado, y no marca nada verificado sin la comprobación que lo sustente.
5. Publicación de PR y CI: solo el orquestador. Ningún merge sin autorización del propietario.

## Formato obligatorio de informe

Todo especialista devuelve: agente y especialización; commit auditado/implementado; alcance revisado; skills utilizadas (y limitaciones de carga); archivos inspeccionados; hallazgos **P0–P3** con severidades propias de su rol; evidencias con archivo y línea; procedimiento de reproducción; impacto técnico o pedagógico; corrección mínima propuesta; pruebas realizadas y resultados; limitaciones y verificaciones no realizadas; veredicto final. No declarar superada una auditoría cuando existan comprobaciones críticas pendientes.
