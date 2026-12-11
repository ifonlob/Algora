# Equipo permanente de agentes especialistas

Equipo de subagentes personalizados de Algora (OpenCode **v2.5.0**, formato V2 de agentes: Markdown en `.opencode/agents/` con frontmatter `description` + `mode: subagent` + `permissions`). Son perfiles reutilizables; no sustituyen a `AGENTS.md`, que sigue gobernando selección, límites y flujo Git (§6.2).

## Especialistas

| Agente | Cuándo invocarle | Edición | Red |
|---|---|---|---|
| `mathematical-engineer` | BKT, Elo, FSRS-7, híbrido; fórmulas, invariantes, oráculos, Brier/log loss/calibración | Sí, en su worktree asignado | Sí (fuentes primarias) |
| `learning-scientist` | Coherencia pedagógica, taxonomía, grafo, transferencia, diseño de experimentos | Sí, en su worktree asignado | Sí (evidencia citada) |
| `software-architect` | Arquitectura, contratos API, transacciones, migraciones, conflictos entre ramas | No (`edit: deny`) | No |
| `qa-engineer` | Verificación independiente: PostgreSQL real, concurrencia, regresiones, combinación de ramas | No (`edit: deny`; sí ejecuta tests) | No |
| `ux-ui-engineer` | Inicio/Progreso/Plan/práctica, estimaciones honestas, accesibilidad, `DESIGN.md` | Sí, en su worktree asignado | No |
| `security-reviewer` | Runner/aislamiento, recursos, privacidad/IA, copias/restauración, modo sombra sin efectos | No (`edit: deny`) | No |

**Modelos**: ningún agente declara `model:`; por la semántica V2, un subagente sin modelo configurado **hereda el de la sesión padre**. No hay identificadores de modelo inventados ni fijados por agente.

**Permisos efectivos** (los impone OpenCode, no solo el prompt; la última regla coincidente gana):

- Los cuatro perfiles de revisión (`software-architect`, `qa-engineer`, `security-reviewer`) tienen `edit: deny` en todo y `subagent: deny` (sin delegación recursiva). `qa-engineer` además puede ejecutar `./mvnw`, `npm/npx`, `scripts/task check|ci|review` y `gh pr checks`; `software-architect` solo git de lectura + compilación/tests; `security-reviewer` git de lectura, tests Maven acotados y `python3 scripts/verify-sandbox.py`.
- Los tres perfiles implementadores pueden editar y ejecutar shell, con **denegación posterior** (gana sobre el `allow` general) de `git push|merge|commit|branch|switch|checkout|worktree`, `gh pr*` y `scripts/task pr|ready`: el orquestador conserva commits y PR (§3.1 de `AGENTS.md`).

## Skills

Cada agente lista sus preferentes en su prompt y debe cargarlas con la herramienta `skill`; si la carga nativa falla, consulta la copia local en `.agents/skills/<id>/SKILL.md` y **registra la limitación** en su informe. Disponibilidad comprobada al configurar el equipo (proyecto `.agents/skills/`, 14 skills): disponibles `property-based-testing`, `test-driven-development`, `systematic-debugging`, `python-pro`, `verification-before-completion`, `writing-plans`, `prompt-engineer`, `differential-review`. **No instaladas** en este repositorio a fecha de configuración: `spring-boot-engineer`, `api-designer`, `postgres-pro`, `secure-code-guardian`, `playwright-expert`, `impeccable`, `typescript-pro`, `vercel-react-best-practices`, `web-design-guidelines` — los agentes que las prefieren deben declarar esa ausencia en vez de simular su uso, y apoyarse en `AGENTS.md`, los contratos del repo y la documentación oficial que les facilite el orquestador.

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
