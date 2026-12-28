package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class Practice {
    enum Scheme { GENERIC, COUNT, SENTINEL, SENTINEL_MULTI, EOF, SINGLE }
    enum Work { NEW, ACTIVE, PARKED, REVIEW }
    enum Origin { PUBLIC, PERSONAL, VALIDATED, PROPOSED }
    enum Verdict { AC, WA, PE, CE, RTE, TLE, MLE, RF, OTRO }
    enum Confidence { BAJA, MEDIA, ALTA }

    record Draft(UUID version, String code, OffsetDateTime updatedAt, Language language) {}
    record SaveDraft(UUID version, @NotNull @Size(max = 65536) String code, Language language) {}
    record Revision(UUID id, String code, String name, String kind, UUID restoredFrom, OffsetDateTime createdAt, Language language) {}
    record Milestone(@NotNull @Size(max = 65536) String code, @NotBlank @Size(max = 100) String name, Language language) {}
    record Restore(@NotNull UUID revisionId, UUID version) {}
    record Restored(Draft draft, Revision revision) {}
    record Classification(@NotNull @Min(1) @Max(5) Integer level,
                          @NotNull @Size(max = 12) List<@NotBlank @Size(max = 60) String> concepts,
                          @NotNull @Size(max = 12) List<@NotBlank @Size(max = 60) String> prerequisites,
                          @NotBlank @Size(max = 400) String reason, @NotNull Confidence confidence) {}
    record Study(UUID version, @NotNull Work work, @NotNull Boolean favorite,
                 @NotNull @Size(max = 12000) String notes, @Min(1) @Max(5) Integer personalLevel,
                 LocalDate reviewAt, Scheme inputScheme, @Valid Classification classification,
                 @NotNull @Size(max = 24000) String privateStatement) {}
    record Case(UUID id, Origin origin, String name, String stdin, String expected, String sourceVersion,
                String validation, String validatedFor, OffsetDateTime createdAt) {}
    record NewCase(@NotNull Origin origin, @NotBlank @Size(max = 100) String name,
                   @NotNull @Size(max = 65536) String stdin, @Size(max = 65536) String expected,
                   @Size(max = 2000) String validation) {}
    /**
     * Declaración de un resultado oficial. Los campos tras {@code reference}
     * son opcionales y aditivos (corrección A): {@code clientOperationId} es la
     * clave de idempotencia de la operación de declaración (un UUID por
     * intento de envío, reutilizado en reintentos); {@code sessionId} enlaza
     * la declaración con la sesión en que se practicó el código enviado;
     * {@code correctsId} señala qué declaración anterior corrige esta.
     * Desde #108, un AC nuevo vinculado a una sesión abierta la cierra en la
     * misma transacción (ver {@code Learning.declareOfficial}): los tres
     * últimos campos son la declaración de cierre que el usuario hace en el
     * propio diálogo de confirmación —reflexión opcional, autonomía
     * declarada y programación del repaso—, y quedan a null/false si el
     * cliente no los envía (sin sesión vinculada no tienen efecto).
     * Los constructores cortos y el JSON antiguo sin estos campos siguen
     * funcionando (quedan a null).
     */
    record Declare(@NotNull UUID revisionId, @NotNull Verdict verdict, @NotNull @PastOrPresent LocalDate date,
                   @NotBlank @Size(max = 250) String reference,
                   UUID clientOperationId, UUID sessionId, UUID correctsId,
                   @Size(max = 4000) String reflection, Boolean autonomous, Boolean scheduleReview,
                   @Size(max = 5) String reviewRating) {
        Declare(UUID revisionId, Verdict verdict, LocalDate date, String reference) {
            this(revisionId, verdict, date, reference, null, null, null, null, null, null, null);
        }

        Declare(UUID revisionId, Verdict verdict, LocalDate date, String reference,
                UUID clientOperationId, UUID sessionId, UUID correctsId) {
            this(revisionId, verdict, date, reference, clientOperationId, sessionId, correctsId, null, null, null, null);
        }

        Declare(UUID revisionId, Verdict verdict, LocalDate date, String reference,
                UUID clientOperationId, UUID sessionId, UUID correctsId,
                String reflection, Boolean autonomous, Boolean scheduleReview) {
            this(revisionId, verdict, date, reference, clientOperationId, sessionId, correctsId,
                    reflection, autonomous, scheduleReview, null);
        }
    }

    /** Resultado de una declaración: la fila y si esta llamada la insertó (no es un reintento). */
    record DeclareOutcome(Official official, boolean fresh) {}
    record Official(UUID id, UUID revisionId, Verdict verdict, LocalDate date, String reference, String provenance,
                    OffsetDateTime declaredAt, UUID clientOperationId, UUID sessionId, UUID correctsId) {
        Official(UUID id, UUID revisionId, Verdict verdict, LocalDate date, String reference, String provenance) {
            this(id, revisionId, verdict, date, reference, provenance, null, null, null, null);
        }
    }
    record PersonalProblem(@NotBlank @Size(max = 200) String url, @NotBlank @Size(max = 300) String title,
                           @NotBlank @Size(max = 24000) String statement) {}

    private record StoredOfficial(Official official, String closeFingerprint) {}
    private final Db db;

    Practice(Db db) { this.db = db; }

    void requireProblem(int id) {
        if (!Boolean.TRUE.equals(db.sql.queryForObject("SELECT EXISTS(SELECT 1 FROM problem WHERE id=?)",
                Boolean.class, id))) {
            throw Api.missing("El reto no está en el catálogo. Puedes importarlo por su enlace oficial.");
        }
    }

    Draft draft(int id, Language language) {
        Draft draft = db.one("SELECT version,code,updated_at,language FROM draft WHERE problem_id=? AND language=?",
                this::draftRow, id, language.name());
        return draft != null ? draft : new Draft(null, null, null, language);
    }

    Map<Language, Draft> drafts(int id) {
        var drafts = new EnumMap<Language, Draft>(Language.class);
        for (Language language : Language.values()) drafts.put(language, new Draft(null, null, null, language));
        db.sql.query("SELECT version,code,updated_at,language FROM draft WHERE problem_id=?", this::draftRow, id)
                .forEach(draft -> drafts.put(draft.language(), draft));
        return drafts;
    }

    Draft latestDraft(int id) {
        return db.one("""
                SELECT version,code,updated_at,language FROM draft WHERE problem_id=?
                ORDER BY updated_at DESC,language LIMIT 1
                """, this::draftRow, id);
    }

    Draft save(int id, UUID generation, SaveDraft save) {
        Db.checkedText(save.code(), 65536, "El código");
        return db.write(generation, () -> {
            requireProblem(id);
            return replaceDraft(id, Language.orJava(save.language()), save.version(), save.code(), true);
        });
    }

    private Draft replaceDraft(int id, Language language, UUID base, String code, boolean acceptSame) {
        Draft result = base == null
                ? db.one("""
                        INSERT INTO draft(problem_id,language,version,code) VALUES (?,?,gen_random_uuid(),?)
                        ON CONFLICT DO NOTHING RETURNING version,code,updated_at,language
                        """, this::draftRow, id, language.name(), code)
                : db.one("""
                        UPDATE draft SET version=gen_random_uuid(), code=?, updated_at=now()
                        WHERE problem_id=? AND language=? AND version=? RETURNING version,code,updated_at,language
                        """, this::draftRow, code, id, language.name(), base);
        if (result != null) return result;
        Draft current = draft(id, language);
        if (acceptSame && Objects.equals(current.code(), code)) return current;
        throw new Api(409, "borrador_en_conflicto",
                "Hay un borrador más reciente. Compara los dos antes de escoger cuál conservar.");
    }

    private Draft draftRow(ResultSet row, int ignored) throws SQLException {
        return new Draft(row.getObject("version", UUID.class), row.getString("code"),
                row.getObject("updated_at", OffsetDateTime.class), Language.valueOf(row.getString("language")));
    }

    Revision milestone(int id, UUID generation, Milestone input) {
        return db.write(generation, () -> {
            requireProblem(id);
            return addRevision(id, Language.orJava(input.language()), input.code(), input.name(), "MANUAL", null);
        });
    }

    Revision addRevision(int problem, Language language, String code, String name, String kind, UUID restoredFrom) {
        Db.checkedText(code, 65536, "El código");
        Db.checkedText(name, 400, "El nombre");
        return db.one("""
                INSERT INTO revision(problem_id,language,code,name,kind,restored_from) VALUES (?,?,?,?,?,?)
                RETURNING *
                """, this::revisionRow, problem, language.name(), code, name, kind, restoredFrom);
    }

    Restored restore(int id, UUID generation, Restore restore) {
        return db.write(generation, () -> {
            Revision previous = revision(id, restore.revisionId());
            Draft draft = replaceDraft(id, previous.language(), restore.version(), previous.code(), false);
            return new Restored(draft, addRevision(id, previous.language(), previous.code(), "Restauración", "RESTORE", previous.id()));
        });
    }

    Revision revision(int id, UUID revision) {
        Revision row = db.one("""
                SELECT * FROM revision WHERE problem_id=? AND id=?
                """, this::revisionRow, id, revision);
        if (row == null) throw Api.missing("No existe esa revisión para este reto.");
        return row;
    }

    List<Revision> revisions(int id, int page) {
        return db.sql.query("""
                SELECT id,NULL::text AS code,name,kind,restored_from,created_at,language FROM revision WHERE problem_id=?
                ORDER BY created_at DESC, id LIMIT 30 OFFSET ?
                """, this::revisionRow, id, page * 30L);
    }

    private Revision revisionRow(ResultSet row, int ignored) throws SQLException {
        return new Revision(row.getObject("id", UUID.class), row.getString("code"), row.getString("name"),
                row.getString("kind"), row.getObject("restored_from", UUID.class),
                row.getObject("created_at", OffsetDateTime.class), Language.valueOf(row.getString("language")));
    }

    Study study(int id) {
        Study data = db.one("""
                SELECT version,work,favorite,notes,personal_level,review_at,input_scheme,classification,private_statement
                FROM study WHERE problem_id=?
                """, this::studyRow, id);
        return data != null ? data : new Study(null, latestDraft(id) == null ? Work.NEW : Work.ACTIVE,
                false, "", null, null, null, null, "");
    }

    private Study studyRow(ResultSet row, int ignored) throws SQLException {
        String scheme = row.getString("input_scheme");
        JsonNode classification = db.node(row, "classification");
        return new Study(row.getObject("version", UUID.class), Work.valueOf(row.getString("work")),
                row.getBoolean("favorite"), row.getString("notes"), row.getObject("personal_level", Integer.class),
                row.getObject("review_at", LocalDate.class), scheme == null ? null : Scheme.valueOf(scheme),
                classification == null ? null : db.json.convertValue(classification, Classification.class),
                row.getString("private_statement"));
    }

    Study updateStudy(int id, UUID generation, Study input) {
        Db.checkedText(input.notes(), 48000, "Las notas");
        Db.checkedText(input.privateStatement(), 96000, "El enunciado personal");
        return db.write(generation, () -> {
            requireProblem(id);
            Study previous = study(id);
            String scheme = input.inputScheme() == null ? null : input.inputScheme().name();
            String classification = input.classification() == null ? null : db.encode(input.classification());
            boolean changed = !Objects.equals(input.classification(), previous.classification());
            String classificationSource = classification != null && changed ? currentSource(id) : null;
            int count = input.version() == null
                    ? db.sql.update("""
                        INSERT INTO study(problem_id, version, work,favorite,notes,personal_level,review_at,input_scheme,
                                          classification,private_statement,classification_source_version)
                        VALUES (?, gen_random_uuid(), ?,?,?,?,?,?,?::jsonb,?,?) ON CONFLICT DO NOTHING
                        """, id, input.work().name(), input.favorite(), input.notes(), input.personalLevel(),
                        input.reviewAt(), scheme, classification, input.privateStatement(), classificationSource)
                    : db.sql.update("""
                        UPDATE study SET version=gen_random_uuid(), work=?,favorite=?,notes=?,personal_level=?,review_at=?,
                            input_scheme=?,classification=?::jsonb,private_statement=?,updated_at=now(),
                            classification_source_version=CASE WHEN ? THEN ? ELSE classification_source_version END
                        WHERE problem_id=? AND version=?
                        """, input.work().name(), input.favorite(), input.notes(), input.personalLevel(), input.reviewAt(),
                        scheme, classification, input.privateStatement(), changed, classificationSource, id, input.version());
            if (count != 1) throw Api.conflict("Tu ficha cambió en otra pestaña. Reabre el reto para editar la versión actual.");
            if (changed) {
                db.sql.update("""
                        INSERT INTO classification_change(problem_id,previous,replacement) VALUES (?,?::jsonb,?::jsonb)
                        """, id, db.encode(previous.classification()), db.encode(input.classification()));
            }
            return study(id);
        });
    }

    List<Case> tests(int id, int page) {
        return db.sql.query("""
                SELECT t.id,t.origin,t.name,t.stdin,t.expected,t.source_version,t.validation,t.validated_for,t.created_at
                FROM test_case t WHERE t.problem_id=? AND
                  (t.origin<>'PUBLIC' OR EXISTS (SELECT 1 FROM problem_source s
                   WHERE s.problem_id=t.problem_id AND s.fingerprint=t.source_version AND s.current))
                ORDER BY (t.origin='PUBLIC') DESC,t.created_at,t.id LIMIT 30 OFFSET ?
                """, this::caseRow, id, page * 30L);
    }

    Case test(int problem, UUID id) {
        Case value = db.one("""
                SELECT id,origin,name,stdin,expected,source_version,validation,validated_for,created_at
                FROM test_case WHERE problem_id=? AND id=?
                """, this::caseRow, problem, id);
        if (value == null) throw Api.missing("Una prueba ya no está disponible en este reto.");
        return value;
    }

    Case addTest(int problem, UUID generation, NewCase input) {
        if (input.origin() == Origin.PUBLIC) throw Api.invalid("Las muestras públicas proceden del ZIP oficial.");
        if (input.origin() == Origin.VALIDATED && (input.expected() == null
                || input.validation() == null || input.validation().isBlank())) {
            throw Api.invalid("Indica la salida y el método independiente con el que la verificaste.");
        }
        Db.checkedText(input.name(), 400, "El nombre");
        Db.checkedText(input.stdin(), 65536, "La entrada");
        Db.checkedText(input.expected(), 65536, "La salida");
        Db.checkedText(input.validation(), 8000, "La validación");
        return db.write(generation, () -> {
            requireProblem(problem);
            return db.one("""
                    INSERT INTO test_case(problem_id,origin,name,stdin,expected,validation,validated_for) VALUES (?,?,?,?,?,?,?)
                    RETURNING id,origin,name,stdin,expected,source_version,validation,validated_for,created_at
                    """, this::caseRow, problem, input.origin().name(), input.name(), input.stdin(),
                    input.expected(), input.validation(), input.origin() == Origin.VALIDATED ? currentSource(problem) : null);
        });
    }

    String currentSource(int problem) {
        return db.one("SELECT fingerprint FROM problem_source WHERE problem_id=? AND current", (row, n) -> row.getString(1), problem);
    }

    int personalProblem(UUID generation, PersonalProblem input) {
        int id = Importer.problemId(input.url());
        Db.checkedText(input.title(), 1200, "El título");
        Db.checkedText(input.statement(), 96000, "El enunciado personal");
        return db.write(generation, () -> {
            if (db.sql.update("INSERT INTO problem(id,title,personal_only) VALUES (?,?,true) ON CONFLICT DO NOTHING", id, input.title()) != 1) {
                throw Api.conflict("Ya existe esa ficha. Puedes añadir el enunciado personal desde sus Notas.");
            }
            db.sql.update("""
                    INSERT INTO study(problem_id,version,work,favorite,notes,private_statement,personal_title)
                    VALUES (?,gen_random_uuid(),'NEW',false,'',?,?)
                    """, id, input.statement(), input.title());
            return id;
        });
    }

    private Case caseRow(ResultSet row, int ignored) throws SQLException {
        return new Case(row.getObject("id", UUID.class), Origin.valueOf(row.getString("origin")),
                row.getString("name"), row.getString("stdin"), row.getString("expected"), row.getString("source_version"),
                row.getString("validation"), row.getString("validated_for"), row.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * Declara un resultado oficial sobre una revisión del reto. El instante
     * de registro ({@code declared_at}) lo fija siempre el servidor al
     * insertar; {@code date} sigue siendo la fecha declarada del envío.
     * <p>
     * Con {@code clientOperationId} la operación es idempotente por
     * (reto, operación): un reintento con el mismo payload (incluidos los
     * campos canónicos de cierre) devuelve la fila ya registrada; el mismo id
     * con payload distinto es un conflicto 409. En concurrencia usa
     * {@code ON CONFLICT ... DO NOTHING RETURNING} para no abortar la
     * transacción PostgreSQL ({@code 25P02}) ni ocultar otros errores. Sin id
     * se mantiene la inserción libre de siempre.
     */
    Official declare(int problem, UUID generation, Declare request) {
        return declareOutcome(problem, generation, request).official();
    }

    /**
     * Como {@link #declare}, pero distinguiendo el alta nueva del reintento
     * idempotente: solo un AC recién insertado puede cerrar su sesión
     * vinculada (ver {@code Learning.declareOfficial}, #108). Quien llama a
     * {@code declare} directamente (pruebas del servicio) conserva el
     * comportamiento histórico de solo registrar.
     */
    DeclareOutcome declareOutcome(int problem, UUID generation, Declare request) {
        Db.checkedText(request.reference(), 1000, "La referencia");
        Db.checkedText(request.reflection(), 16000, "La reflexión");
        Learning.parseReviewRating(request.reviewRating());
        if (request.clientOperationId() == null) {
            return db.write(generation, () -> new DeclareOutcome(insertOfficial(problem, request, false).official(), true));
        }
        return db.write(generation, () -> {
            StoredOfficial existing = byClientOperation(problem, request.clientOperationId());
            if (existing != null) return verifyRetry(problem, existing, request);
            StoredOfficial inserted = insertOfficial(problem, request, true);
            if (inserted != null) {
                return new DeclareOutcome(inserted.official(), true);
            }
            StoredOfficial raced = byClientOperation(problem, request.clientOperationId());
            if (raced == null) {
                throw Api.conflict("Esa operación de declaración ya está en curso. Vuelve a intentarlo.");
            }
            return verifyRetry(problem, raced, request);
        });
    }

    private DeclareOutcome verifyRetry(int problem, StoredOfficial existing, Declare request) {
        if (!samePayload(existing.official(), request)) {
            throw Api.conflict("Esa operación de declaración ya se registró con otros datos. "
                    + "Revisa el resultado ya guardado antes de declarar de nuevo.");
        }
        if (existing.closeFingerprint() == null) {
            throw Api.conflict("Esa operación de declaración pertenece a una versión anterior sin huella de cierre verificable. "
                    + "Consulta los resultados oficiales ya guardados antes de declarar de nuevo.");
        }
        if (!existing.closeFingerprint().equals(closeFingerprint(problem, request))) {
            throw Api.conflict("Esa operación de declaración ya se registró con otros datos de cierre. "
                    + "Revisa el resultado ya guardado antes de declarar de nuevo.");
        }
        return new DeclareOutcome(existing.official(), false);
    }

    private static String closeFingerprint(int problem, Declare request) {
        Learning.ReviewRating rating = Learning.parseReviewRating(request.reviewRating());
        String reflection = request.reflection() == null ? "" : request.reflection();
        byte[] reflectionBytes = reflection.getBytes(StandardCharsets.UTF_8);
        boolean autonomous = Boolean.TRUE.equals(request.autonomous());
        boolean scheduleReview = Boolean.TRUE.equals(request.scheduleReview());
        String canonical = "algora-official-close-v1\0" + problem + "\0" + request.clientOperationId()
                + "\0" + reflectionBytes.length + ":" + reflection
                + "\0" + (autonomous ? "1" : "0") + "\0" + (scheduleReview ? "1" : "0");
        if (rating != null) {
            canonical += "\0rating:" + rating.name();
        }
        return Db.hash(canonical);
    }

    private StoredOfficial insertOfficial(int problem, Declare request, boolean idempotent) {
        revision(problem, request.revisionId());
        requireLinkedProblem(problem, request.sessionId(), "La sesión indicada no existe en este reto.",
                "La sesión indicada no pertenece a este reto.");
        requireLinkedProblem(problem, request.correctsId(),
                "El resultado que se corrige no existe en este reto.",
                "El resultado que se corrige no pertenece a este reto.", "official_result");
        String fingerprint = idempotent ? closeFingerprint(problem, request) : null;
        String conflictClause = idempotent
                ? "ON CONFLICT (problem_id, client_operation_id) WHERE client_operation_id IS NOT NULL DO NOTHING "
                : "";
        return db.one("""
                INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference,
                    declared_at,client_operation_id,session_id,corrects_id,close_fingerprint_v1)
                VALUES (?,?,?,?,?,statement_timestamp(),?,?,?,?)
                """ + conflictClause + """
                RETURNING id,revision_id,verdict,submitted_on,reference,declared_at,client_operation_id,session_id,corrects_id,close_fingerprint_v1
                """, this::storedOfficialRow, problem, request.revisionId(), request.verdict().name(), request.date(),
                request.reference(), request.clientOperationId(), request.sessionId(), request.correctsId(), fingerprint);
    }

    /**
     * Valida que un enlace opcional (sesión o corrección) exista y sea del
     * mismo reto. La sesión no tiene por qué estar abierta: un AC declarado
     * tras el cierre se guarda (no reescribe la observación ya capturada).
     */
    private void requireLinkedProblem(int problem, UUID linkedId, String missing, String otherProblem) {
        requireLinkedProblem(problem, linkedId, missing, otherProblem, "practice_session");
    }

    private void requireLinkedProblem(int problem, UUID linkedId, String missing, String otherProblem, String table) {
        if (linkedId == null) return;
        Integer owner = db.one("SELECT problem_id FROM " + table + " WHERE id=?",
                (row, ignored) -> row.getObject("problem_id", Integer.class), linkedId);
        if (owner == null) throw Api.missing(missing);
        if (owner != problem) throw Api.invalid(otherProblem);
    }

    private static boolean samePayload(Official existing, Declare request) {
        return Objects.equals(existing.revisionId(), request.revisionId())
                && existing.verdict() == request.verdict()
                && Objects.equals(existing.date(), request.date())
                && Objects.equals(existing.reference(), request.reference())
                && Objects.equals(existing.sessionId(), request.sessionId())
                && Objects.equals(existing.correctsId(), request.correctsId());
    }

    private StoredOfficial byClientOperation(int problem, UUID clientOperationId) {
        return db.one("""
                SELECT id,revision_id,verdict,submitted_on,reference,declared_at,client_operation_id,session_id,corrects_id,close_fingerprint_v1
                FROM official_result WHERE problem_id=? AND client_operation_id=?
                """, this::storedOfficialRow, problem, clientOperationId);
    }

    private StoredOfficial storedOfficialRow(ResultSet row, int ignored) throws SQLException {
        return new StoredOfficial(officialRow(row, ignored), row.getString("close_fingerprint_v1"));
    }

    Official officialById(int problem, UUID officialId) {
        return db.one("""
                SELECT id,revision_id,verdict,submitted_on,reference,declared_at,client_operation_id,session_id,corrects_id
                FROM official_result WHERE problem_id=? AND id=?
                """, this::officialRow, problem, officialId);
    }

    List<Official> official(int id, int page) {
        return db.sql.query("""
                SELECT id,revision_id,verdict,submitted_on,reference,declared_at,client_operation_id,session_id,corrects_id
                FROM official_result WHERE problem_id=?
                ORDER BY submitted_on DESC,id LIMIT 30 OFFSET ?
                """, this::officialRow, id, page * 30L);
    }

    private Official officialRow(ResultSet row, int ignored) throws SQLException {
        return new Official(row.getObject("id", UUID.class), row.getObject("revision_id", UUID.class),
                Verdict.valueOf(row.getString("verdict")), row.getObject("submitted_on", LocalDate.class),
                row.getString("reference"), "DECLARADO",
                row.getObject("declared_at", OffsetDateTime.class),
                row.getObject("client_operation_id", UUID.class), row.getObject("session_id", UUID.class),
                row.getObject("corrects_id", UUID.class));
    }
}
