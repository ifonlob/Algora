package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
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
    enum Scheme { GENERIC, COUNT, SENTINEL, EOF, SINGLE }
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
    record Declare(@NotNull UUID revisionId, @NotNull Verdict verdict, @NotNull @PastOrPresent LocalDate date,
                   @NotBlank @Size(max = 250) String reference) {}
    record Official(UUID id, UUID revisionId, Verdict verdict, LocalDate date, String reference, String provenance) {}
    record PersonalProblem(@NotBlank @Size(max = 200) String url, @NotBlank @Size(max = 300) String title,
                           @NotBlank @Size(max = 24000) String statement) {}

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

    Official declare(int problem, UUID generation, Declare request) {
        Db.checkedText(request.reference(), 1000, "La referencia");
        return db.write(generation, () -> {
            revision(problem, request.revisionId());
            return db.one("""
                    INSERT INTO official_result(problem_id,revision_id,verdict,submitted_on,reference)
                    VALUES (?,?,?,?,?) RETURNING id,revision_id,verdict,submitted_on,reference
                    """, this::officialRow, problem, request.revisionId(), request.verdict().name(), request.date(),
                    request.reference());
        });
    }

    List<Official> official(int id, int page) {
        return db.sql.query("""
                SELECT id,revision_id,verdict,submitted_on,reference FROM official_result WHERE problem_id=?
                ORDER BY submitted_on DESC,id LIMIT 30 OFFSET ?
                """, this::officialRow, id, page * 30L);
    }

    private Official officialRow(ResultSet row, int ignored) throws SQLException {
        return new Official(row.getObject("id", UUID.class), row.getObject("revision_id", UUID.class),
                Verdict.valueOf(row.getString("verdict")), row.getObject("submitted_on", LocalDate.class),
                row.getString("reference"), "DECLARADO");
    }
}
