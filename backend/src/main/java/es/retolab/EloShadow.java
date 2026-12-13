package es.retolab;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Prototipo Elo personal en modo sombra (R-608, política {@code elo-v1}).
 *
 * <p><b>Elegibilidad (distinta de BKT).</b> Se recorren todas las filas de
 * {@code learning_observation} en orden {@code finished_at ASC,
 * session_id ASC}. Solo son candidatas las {@code INCLUDED} con categoría
 * {@code AUTONOMOUS_SOLVED}/{@code ASSISTED_SOLVED} (S=1); entre las de un
 * mismo problema solo cuenta la <b>primera</b> candidata —las demás son
 * «posteriores ignoradas»—. La primera candidata consume la oportunidad
 * del problema: si no es anclable se cuenta como «sin ancla» (estimación
 * insuficiente) y las posteriores siguen siendo posteriores ignoradas, no
 * una segunda ocasión. {@code REVIEW} nunca actualiza (mide retención,
 * dominio de R-604/FSRS) y todo {@code EXCLUDED} nunca actualiza (en v1
 * no hay negativos fiables: un fallo de compilación no es S=0). Con los
 * datos actuales solo hay actualizaciones con S=1; el núcleo
 * {@link Elo} sí acepta S=0 explícito para negativos futuros evaluables.
 *
 * <p><b>Anclas congeladas.</b> La dificultad D de un problema aplicado
 * sale del nivel de su clasificación <b>revisada</b> (nunca provisional,
 * nunca del volumen), fijada en la tabla {@code elo_anchor} por
 * (problema, clave de huella congelada, política) en el primer uso. La
 * clave sale de la observación que se ancla prefiriendo su
 * {@code classification_version} congelada (hash del JSON completo,
 * nivel incluido: liga el nivel y no mezcla clasificaciones distintas
 * bajo una misma fuente); solo sin ella se usa {@code reviewed_source}
 * y, en última instancia, {@code classification_source_version}. Sin
 * fila de ancla aún, el nivel se deriva de la clasificación revisada
 * vigente ({@link Catalog#reviewedLevel}) solo si la huella congelada
 * liga ese nivel: si la observación trae {@code classification_version}
 * (en capturas reales REVIEWED siempre la trae) se exige igualdad con
 * la versión vigente —la huella de fuente sola no liga el nivel—; el OR
 * por versión de fuente/{@code reviewed_source} queda solo como fallback
 * cuando la versión congelada falta. Si no hay coincidencia no se
 * inventa dificultad y la oportunidad cuenta como «sin ancla». Si el
 * nivel revisado cambia <b>después</b> de fijar el ancla, el replay
 * histórico sigue usando el ancla ya fijada para la huella congelada de
 * cada observación; si cambia <b>antes</b> del primer uso (o entre la
 * copia y la restauración) y el ancla aún no existe, la oportunidad
 * pasa a «sin ancla» en vez de aplicar el nivel nuevo equivocado.
 *
 * <p><b>Persistencia y sombra.</b> {@code elo_anchor} y
 * {@code elo_shadow_snapshot} (rating, aplicadas, última aplicada,
 * params, {@code computed_at}) son proyecciones reconstruibles: quedan
 * fuera de la copia v3 y {@code Backup} las descarta al borrar/restaurar;
 * tras restaurar se derivan de nuevo desde la pedagogía restaurada y las
 * huellas congeladas en las observaciones restauradas si la
 * clasificación revisada no cambió desde la captura (si cambió solo el
 * nivel bajo la misma huella de fuente, la oportunidad queda «sin
 * ancla»: nunca una D equivocada). {@link #shadow}
 * recalcula (replaya + reproyecta) antes de responder, nunca lee el
 * snapshot como verdad; con 0 aplicadas no persiste snapshot ni anclas
 * (sin filas fantasma) y borra un snapshot previo. El listado por
 * problema se acota a {@link #MAX_PROBLEMS} con {@code totalProblems}/
 * {@code truncated} (el rating y los conteos siempre cubren todo el
 * historial). Este servicio no modifica dashboard, {@code pedagogia-v1},
 * progreso ni fechas de repaso; no hay frontend en este incremento.
 */
@Service
class EloShadow {
    static final String MODE = "shadow";
    static final int MAX_PROBLEMS = 200;
    private static final int MAX_ANCHOR_KEY_LENGTH = 255;

    record Counts(int applied, int posteriorIgnored, int reviewIgnored, int withoutAnchor, int excluded) {}

    record AppliedProblem(int problemId, int level, double difficulty, double expected, int score,
                          boolean inHypothesisBand, OffsetDateTime finishedAt, UUID sessionId,
                          String reviewedSource) {}

    record ShadowReport(String mode, boolean calibrated, String policyVersion, Elo.Params params,
                        double rating, Counts counts, int bandSupport, List<AppliedProblem> problems,
                        int totalProblems, boolean truncated, OffsetDateTime computedAt) {
        ShadowReport {
            problems = List.copyOf(problems);
        }
    }

    private record Observation(int problemId, UUID sessionId, OffsetDateTime finishedAt, String decision,
                               String category, String classificationStatus,
                               String classificationSourceVersion, String classificationVersion,
                               String reviewedSource) {}

    private record Anchor(int level, double difficulty) {}

    private final Db db;
    private final Catalog catalog;

    EloShadow(Db db, Catalog catalog) {
        this.db = db;
        this.catalog = catalog;
    }

    /**
     * Replaya todas las observaciones en orden fijo y devuelve el informe
     * en sombra. La lectura puede reproyectar anclas/snapshot (escritura
     * derivada) en una sola transacción; como siempre se recalcula antes
     * de responder, una proyección rancia por una carrera con
     * restore/delete se autocorrige en la siguiente lectura.
     */
    ShadowReport shadow() {
        return db.transaction(() -> {
            var observations = db.sql.query("""
                    SELECT problem_id,session_id,finished_at,decision,category,classification_status,
                        classification_source_version,classification_version,reviewed_source
                    FROM learning_observation
                    ORDER BY finished_at ASC, session_id ASC
                    """, (row, n) -> new Observation(row.getInt("problem_id"),
                    row.getObject("session_id", UUID.class),
                    row.getObject("finished_at", OffsetDateTime.class),
                    row.getString("decision"), row.getString("category"),
                    row.getString("classification_status"),
                    row.getString("classification_source_version"),
                    row.getString("classification_version"),
                    row.getString("reviewed_source")));

            Set<Integer> seenProblems = new HashSet<>();
            var appliedProblems = new ArrayList<AppliedProblem>();
            int posteriorIgnored = 0;
            int reviewIgnored = 0;
            int withoutAnchor = 0;
            int excluded = 0;
            int bandSupport = 0;
            double rating = Elo.INITIAL_V1.initialRating();
            AppliedProblem lastApplied = null;

            for (Observation observation : observations) {
                if (!"INCLUDED".equals(observation.decision())) {
                    excluded++;
                    continue;
                }
                if ("REVIEW".equals(observation.category())) {
                    reviewIgnored++;
                    continue;
                }
                if (!"AUTONOMOUS_SOLVED".equals(observation.category())
                        && !"ASSISTED_SOLVED".equals(observation.category())) {
                    // Defensa ante una copia artesanal: INCLUDED solo admite
                    // las tres categorías del CHECK de V8; otra cosa no ancla.
                    excluded++;
                    continue;
                }
                // Primera candidata del problema: consume su única oportunidad.
                if (!seenProblems.add(observation.problemId())) {
                    posteriorIgnored++;
                    continue;
                }
                Anchor anchor = anchorFor(observation);
                if (anchor == null) {
                    withoutAnchor++;
                    continue;
                }
                double expected = Elo.expected(rating, anchor.difficulty());
                rating = Elo.update(Elo.INITIAL_V1, rating, anchor.difficulty(), 1);
                boolean inBand = Elo.inHypothesisBand(expected);
                if (inBand) {
                    bandSupport++;
                }
                lastApplied = new AppliedProblem(observation.problemId(), anchor.level(), anchor.difficulty(),
                        expected, 1, inBand, observation.finishedAt(), observation.sessionId(),
                        observation.reviewedSource());
                appliedProblems.add(lastApplied);
            }

            int applied = appliedProblems.size();
            OffsetDateTime computedAt = null;
            if (applied > 0) {
                computedAt = db.one("""
                        INSERT INTO elo_shadow_snapshot(policy_version,rating,applied,
                            last_finished_at,last_session_id,params)
                        VALUES (?,?,?,?,?,?::jsonb)
                        ON CONFLICT(policy_version) DO UPDATE SET
                            rating=excluded.rating,applied=excluded.applied,
                            last_finished_at=excluded.last_finished_at,
                            last_session_id=excluded.last_session_id,
                            params=excluded.params,computed_at=now()
                        RETURNING computed_at
                        """, (row, n) -> row.getObject("computed_at", OffsetDateTime.class),
                        Elo.VERSION, rating, applied, lastApplied.finishedAt(), lastApplied.sessionId(),
                        db.encode(Elo.INITIAL_V1));
            } else {
                db.sql.update("DELETE FROM elo_shadow_snapshot WHERE policy_version=?", Elo.VERSION);
            }

            var listed = appliedProblems.size() > MAX_PROBLEMS
                    ? appliedProblems.subList(0, MAX_PROBLEMS) : appliedProblems;
            return new ShadowReport(MODE, false, Elo.VERSION, Elo.INITIAL_V1, rating,
                    new Counts(applied, posteriorIgnored, reviewIgnored, withoutAnchor, excluded),
                    bandSupport, listed, applied, applied > listed.size(), computedAt);
        });
    }

    /**
     * Ancla (nivel, D) de la primera oportunidad del problema, o
     * {@code null} si no es anclable («sin ancla», nunca se inventa D).
     * Primero manda la fila ya fijada para la huella congelada; solo si
     * no existe se deriva de la clasificación revisada vigente cuando
     * alguna huella congelada coincide con la vigente, y se fija en ese
     * momento.
     */
    private Anchor anchorFor(Observation observation) {
        if (!"REVIEWED".equals(observation.classificationStatus())) {
            return null;
        }
        String anchorKey = anchorKey(observation);
        if (anchorKey == null) {
            return null;
        }
        Anchor existing = db.one("""
                SELECT level,difficulty FROM elo_anchor
                WHERE problem_id=? AND anchor_key=? AND policy_version=?
                """, this::anchorRow, observation.problemId(), anchorKey, Elo.VERSION);
        if (existing != null) {
            return existing;
        }
        Catalog.ReviewedLevel current = catalog.reviewedLevel(observation.problemId());
        if (current == null || !matchesFrozen(observation, current)) {
            return null;
        }
        double difficulty = Elo.INITIAL_V1.difficultyForLevel(current.level());
        db.sql.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,reviewed_source,
                    classification_source_version,classification_version,level,difficulty)
                VALUES (?,?,?,?,?,?,?,?)
                ON CONFLICT(problem_id,anchor_key,policy_version) DO NOTHING
                """, observation.problemId(), anchorKey, Elo.VERSION, observation.reviewedSource(),
                observation.classificationSourceVersion(), observation.classificationVersion(),
                current.level(), difficulty);
        return db.one("""
                SELECT level,difficulty FROM elo_anchor
                WHERE problem_id=? AND anchor_key=? AND policy_version=?
                """, this::anchorRow, observation.problemId(), anchorKey, Elo.VERSION);
    }

    private Anchor anchorRow(ResultSet row, int ignored) throws SQLException {
        return new Anchor(row.getInt("level"), row.getDouble("difficulty"));
    }

    /**
     * Clave de ancla desde las huellas congeladas, o null si no hay ninguna
     * usable. Se prefiere {@code classification_version} (liga el nivel);
     * sin ella, {@code reviewed_source} y por último la versión de fuente.
     */
    private static String anchorKey(Observation observation) {
        for (String candidate : List.of(observation.classificationVersion(),
                observation.reviewedSource(), observation.classificationSourceVersion())) {
            if (candidate != null && !candidate.isBlank() && candidate.length() <= MAX_ANCHOR_KEY_LENGTH) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * ¿Liga lo congelado el nivel de la clasificación revisada vigente?
     * Solo {@code classification_version} (hash del JSON completo, nivel
     * incluido) liga el nivel: si está presente se exige igualdad con la
     * vigente. Las huellas de fuente solo ligan el enunciado, así que el
     * OR por ellas queda únicamente como fallback cuando la versión
     * congelada falta.
     */
    private static boolean matchesFrozen(Observation observation, Catalog.ReviewedLevel current) {
        String frozenVersion = observation.classificationVersion();
        if (frozenVersion != null && !frozenVersion.isBlank()) {
            return frozenVersion.equals(current.version());
        }
        return equalsIfPresent(observation.classificationSourceVersion(), current.sourceVersion())
                || equalsIfPresent(observation.reviewedSource(), current.reviewedSource());
    }

    private static boolean equalsIfPresent(String frozen, String current) {
        return frozen != null && !frozen.isBlank() && frozen.equals(current);
    }
}
