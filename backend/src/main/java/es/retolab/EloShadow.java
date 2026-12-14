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
 * (problema, clave de huella congelada, política) al cerrar la evidencia
 * elegible o al restaurar. La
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
 * cada observación; si cambia <b>antes</b> de fijarla (o entre la
 * copia y la restauración) y el ancla aún no existe, la oportunidad
 * pasa a «sin ancla» en vez de aplicar el nivel nuevo equivocado.
 *
 * <p><b>Persistencia y sombra.</b> El cierre elegible y la restauración
 * fijan anclas dentro de su transacción, bajo el bloqueo de generación.
 * Las copias no llevan anclas; restaurar solo recupera las verificables
 * con la clasificación y huellas restauradas. {@link #shadow} solo lee
 * una foto y recalcula; {@code elo_shadow_snapshot} es una caché anterior
 * que ya no se usa ni se materializa. Con 0 aplicadas el informe no
 * tiene {@code computedAt}. El listado por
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

    private record Observation(int problemId, UUID sessionId, OffsetDateTime startedAt, OffsetDateTime finishedAt,
                               String decision, String category, String classificationStatus,
                               String classificationSourceVersion, String classificationVersion,
                               String reviewedSource, String attemptId) {}

    private record Anchor(int level, double difficulty) {}
    private record Capture(UUID sessionId, Catalog.ClassificationEvidence classification) {}

    private final Db db;
    private final Catalog catalog;

    EloShadow(Db db, Catalog catalog) {
        this.db = db;
        this.catalog = catalog;
    }

    ShadowReport shadow() {
        return db.readSnapshot(() -> readSnapshot(db.snapshotTime()));
    }

    /** Comparativa híbrida: usa la foto de solo lectura ya abierta por el llamante. */
    ShadowReport readSnapshot(OffsetDateTime computedAt) {
        return replay(computedAt, false, null);
    }

    /** Solo dentro del cierre que acaba de capturar la observación, con el bloqueo de generación. */
    void afterObservation(UUID sessionId, Catalog.ClassificationEvidence classification) {
        replay(null, true, new Capture(sessionId, classification));
    }

    /** Dentro del restore, que conserva el bloqueo exclusivo hasta el commit. */
    void rebuildAfterRestore() {
        replay(null, true, null);
    }

    private ShadowReport replay(OffsetDateTime computedAt, boolean materialize, Capture capture) {
        var observations = db.sql.query("""
                SELECT problem_id,session_id,started_at,finished_at,decision,category,classification_status,
                    classification_source_version,classification_version,reviewed_source,evidence
                FROM learning_observation
                ORDER BY finished_at ASC, session_id ASC
                """, (row, n) -> new Observation(row.getInt("problem_id"),
                row.getObject("session_id", UUID.class),
                row.getObject("started_at", OffsetDateTime.class),
                row.getObject("finished_at", OffsetDateTime.class),
                row.getString("decision"), row.getString("category"),
                row.getString("classification_status"),
                row.getString("classification_source_version"),
                row.getString("classification_version"),
                row.getString("reviewed_source"),
                BktShadow.attemptIdOf(db.node(row, "evidence"))));

        // Deduplicación en proyección (fase 4, #58): mismo testigo o sesiones
        // solapadas/tocándose del mismo reto cuentan una sola vez. La primera
        // candidata se decide TRAS deduplicar; las eliminadas solo por dedup
        // conservan su cubeta en counts (candidatas -> posteriorIgnored).
        boolean[] keep = BktShadow.deduplicatedKeep(observations.stream()
                .map(o -> new BktShadow.ProjectionRow(o.problemId(), o.startedAt(), o.finishedAt(), o.attemptId()))
                .toList());

        Set<Integer> seenProblems = new HashSet<>();
        var appliedProblems = new ArrayList<AppliedProblem>();
        int posteriorIgnored = 0;
        int reviewIgnored = 0;
        int withoutAnchor = 0;
        int excluded = 0;
        int bandSupport = 0;
        double rating = Elo.INITIAL_V1.initialRating();

        for (int index = 0; index < observations.size(); index++) {
            Observation observation = observations.get(index);
            if (!keep[index]) {
                if (!"INCLUDED".equals(observation.decision())) {
                    excluded++;
                } else if ("REVIEW".equals(observation.category())) {
                    reviewIgnored++;
                } else if ("AUTONOMOUS_SOLVED".equals(observation.category())
                        || "ASSISTED_SOLVED".equals(observation.category())) {
                    posteriorIgnored++;
                } else {
                    excluded++;
                }
                continue;
            }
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
            Anchor anchor = anchorFor(observation, materialize, capture);
            if (anchor == null) {
                withoutAnchor++;
                continue;
            }
            if (materialize) continue; // El cierre y el restore solo fijan anclas, no calculan un rating global.
            double expected = Elo.expected(rating, anchor.difficulty());
            rating = Elo.update(Elo.INITIAL_V1, rating, anchor.difficulty(), 1);
            boolean inBand = Elo.inHypothesisBand(expected);
            if (inBand) {
                bandSupport++;
            }
            appliedProblems.add(new AppliedProblem(observation.problemId(), anchor.level(), anchor.difficulty(),
                    expected, 1, inBand, observation.finishedAt(), observation.sessionId(),
                    observation.reviewedSource()));
        }

        int applied = appliedProblems.size();
        var listed = applied > MAX_PROBLEMS ? appliedProblems.subList(0, MAX_PROBLEMS) : appliedProblems;
        return new ShadowReport(MODE, false, Elo.VERSION, Elo.INITIAL_V1, rating,
                new Counts(applied, posteriorIgnored, reviewIgnored, withoutAnchor, excluded),
                bandSupport, listed, applied, applied > listed.size(), applied == 0 ? null : computedAt);
    }

    /**
     * Ancla (nivel, D) de la primera oportunidad del problema, o
     * {@code null} si no es anclable («sin ancla», nunca se inventa D).
     * Primero manda la fila ya fijada para la huella congelada; solo si
     * no existe se deriva de la clasificación revisada vigente cuando
     * la huella coincide (o de la clasificación exacta capturada al
     * cerrar). Una consulta nunca materializa el resultado calculado.
     */
    private Anchor anchorFor(Observation observation, boolean persist, Capture capture) {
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
        int level;
        if (capture != null && capture.sessionId().equals(observation.sessionId())
                && equalsIfPresent(observation.classificationVersion(), capture.classification().version())
                && capture.classification().level() != null) {
            level = capture.classification().level();
            if (level < 1 || level > 5) return null;
        } else {
            Catalog.ReviewedLevel current = catalog.reviewedLevel(observation.problemId());
            if (current == null || !matchesFrozen(observation, current)) return null;
            level = current.level();
        }
        double difficulty = Elo.INITIAL_V1.difficultyForLevel(level);
        if (!persist) return new Anchor(level, difficulty);
        int inserted = db.sql.update("""
                INSERT INTO elo_anchor(problem_id,anchor_key,policy_version,reviewed_source,
                    classification_source_version,classification_version,level,difficulty)
                VALUES (?,?,?,?,?,?,?,?)
                ON CONFLICT(problem_id,anchor_key,policy_version) DO NOTHING
                """, observation.problemId(), anchorKey, Elo.VERSION, observation.reviewedSource(),
                observation.classificationSourceVersion(), observation.classificationVersion(),
                level, difficulty);
        if (inserted > 0) return new Anchor(level, difficulty);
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
        for (String candidate : new String[]{observation.classificationVersion(),
                observation.reviewedSource(), observation.classificationSourceVersion()}) {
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
