package es.retolab;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PostConstruct;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@DependsOnDatabaseInitialization
class Importer {
    private static final Logger LOG = LoggerFactory.getLogger(Importer.class);
    private static final Set<String> AUTHOR_LABELS = Set.of("autor", "autora", "autores", "autoras");
    private static final URI BASE = URI.create(Catalog.BASE);
    private static final Pattern PROBLEM = Pattern.compile("id=([1-9][0-9]{2,5})");
    private static final Pattern ARCHIVE = Pattern.compile("/pub/problems/v[0-9]{3,}/[0-9]{2}/sam/[a-zA-Z0-9_.-]+\\.zip");
    private static final Pattern VOLUME = Pattern.compile("/ws/volume/[1-9][0-9]*/problems/?");
    private static final int CAP = 1024 * 1024;
    enum Mode { STARTER, CATALOG, PROBLEM, VOLUME, BATCH }
    static final int BATCH_MAX_IDS = 50;
    static final int PROBLEM_MIN_ID = 100;
    static final int PROBLEM_MAX_ID = 999999;
    /** Códigos estables del informe por ficha de un lote BATCH (R-204). */
    static final String BATCH_SIN_MUESTRA_PUBLICA = "SIN_MUESTRA_PUBLICA";
    static final String BATCH_FALLO_IMPORTACION = "FALLO_IMPORTACION";

    /**
     * {@code ids} es un campo aditivo opcional que solo usa el modo BATCH (lista explícita
     * de fichas); los modos existentes lo ignoran. El constructor de tres argumentos se
     * conserva para no romper a los consumidores actuales.
     */
    record Request(@NotNull Mode mode, @Size(max = 200) String url, Integer volume, List<Integer> ids) {
        Request(Mode mode, String url, Integer volume) { this(mode, url, volume, null); }
    }
    record Job(UUID id, Mode mode, Integer target, String state, int processed, JsonNode errors, OffsetDateTime createdAt) {}
    private record Cached(String etag, String modified, byte[] body, OffsetDateTime at) {}
    private record Download(byte[] body, OffsetDateTime at) {}
    record Sample(String stdin, String expected, String hash) {}
    private record Volume(int internalId, int number, int count) {}
    private record CategoryNode(CatalogTopics.Category category, int direct, int total) {}
    private record Listing(Map<Integer, JsonNode> items, OffsetDateTime observedAt) {}
    static final class SourceLimit extends IOException {
        SourceLimit(int code) { super("El sitio limitó o rechazó la consulta (HTTP " + code + "). Inténtalo más tarde."); }
    }

    private final Db db;
    private final RetolabApplication.Settings settings;
    private final boolean shareWsInterval;
    private final URI baseUri;
    private final boolean allowLoopbackForTests;

    Importer(Db db, RetolabApplication.Settings settings) {
        this(db, settings, false);
    }

    @Autowired
    Importer(Db db, RetolabApplication.Settings settings,
             @Value("${retolab.judge.lookup-enabled:false}") boolean shareWsInterval) {
        this(db, settings, shareWsInterval, BASE, false);
    }

    /** Constructor solo para pruebas locales con transporte HTTP simulado en loopback (nunca en producción). */
    Importer(Db db, RetolabApplication.Settings settings, boolean shareWsInterval,
             URI baseUri, boolean allowLoopbackForTests) {
        this.db = db;
        this.settings = settings;
        this.shareWsInterval = shareWsInterval;
        this.baseUri = baseUri == null ? BASE : baseUri;
        this.allowLoopbackForTests = allowLoopbackForTests;
        if (allowLoopbackForTests) {
            if (!"http".equals(this.baseUri.getScheme()) || !"127.0.0.1".equals(this.baseUri.getHost())) {
                throw new IllegalArgumentException("El transporte de pruebas del importador solo admite http://127.0.0.1.");
            }
        }
    }

    @PostConstruct
    void seed() throws IOException {
        JsonNode seed;
        try (var stream = new ClassPathResource("catalogo-inicial.json").getInputStream()) {
            seed = db.json.readTree(stream);
        }
        List<UUID> recovered = db.write(null, () -> {
            for (JsonNode p : seed) {
                var pedagogy = (ObjectNode) p.deepCopy();
                pedagogy.remove("title");
                db.sql.update("""
                        INSERT INTO problem(id,title,starter,pedagogy,discovered_at)
                        VALUES (?,?,true,?::jsonb,'2026-12-03T00:00:00Z'::timestamptz)
                        ON CONFLICT(id) DO NOTHING
                        """, p.path("id").asInt(), p.path("title").asText(), db.encode(pedagogy));
            }
            List<UUID> requeued = db.sql.query("""
                    UPDATE import_job SET state='QUEUED' WHERE state='RUNNING' RETURNING id
                    """, (row, n) -> row.getObject("id", UUID.class));
            if (settings.loadSamples()) {
                db.sql.update("""
                        INSERT INTO import_job(mode,state)
                        SELECT 'STARTER','QUEUED' WHERE EXISTS(SELECT 1 FROM problem WHERE starter AND checked_at IS NULL)
                        AND NOT EXISTS(SELECT 1 FROM import_job WHERE mode='STARTER') ON CONFLICT DO NOTHING
                        """);
            }
            return requeued;
        });
        recovered.forEach(id -> LOG.info("importacion={} evento=reinicio estado=QUEUED", id));
    }

    Job enqueue(UUID generation, Request request) {
        Integer target = switch (request.mode()) {
            case PROBLEM -> problemId(request.url());
            case VOLUME -> request.volume();
            default -> null;
        };
        if (request.mode() == Mode.VOLUME && (target == null || target < 1 || target > 9999)) {
            throw Api.invalid("Elige un volumen descubierto.");
        }
        List<Integer> batch = request.mode() == Mode.BATCH ? validateBatch(request.ids()) : null;
        return db.write(generation, () -> {
            db.sql.queryForObject("SELECT pg_advisory_xact_lock(854001) IS NULL", Boolean.class);
            Job active = db.one("SELECT * FROM import_job WHERE state IN ('QUEUED','RUNNING')", this::jobRow);
            if (active != null) {
                if (active.mode() == request.mode() && java.util.Objects.equals(active.target(), target)
                        && (batch == null || batchIds(active.id()).equals(batch))) return active;
                throw Api.busy("Ya se está importando contenido. Espera a que termine el trabajo.");
            }
            if (batch != null) {
                return db.one("INSERT INTO import_job(mode,target,batch_ids,state) VALUES (?,NULL,?::jsonb,'QUEUED') RETURNING *",
                        this::jobRow, request.mode().name(), db.encode(batch));
            }
            return db.one("INSERT INTO import_job(mode,target,state) VALUES (?,?,'QUEUED') RETURNING *",
                    this::jobRow, request.mode().name(), target);
        });
    }

    /**
     * Validación del lote antes de crear el trabajo: 1..{@value #BATCH_MAX_IDS} ids distintos,
     * cada uno en el rango válido de problema (100..999999, el mismo del esquema). Sin job
     * parcial ante cualquier incumplimiento.
     */
    private static List<Integer> validateBatch(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            throw Api.invalid("El lote debe incluir al menos un identificador de ficha.");
        }
        if (ids.size() > BATCH_MAX_IDS) {
            throw Api.invalid("El lote admite como máximo " + BATCH_MAX_IDS + " fichas.");
        }
        if (ids.stream().anyMatch(id -> id == null || id < PROBLEM_MIN_ID || id > PROBLEM_MAX_ID)) {
            throw Api.invalid("Cada ficha del lote debe tener un identificador entre " + PROBLEM_MIN_ID
                    + " y " + PROBLEM_MAX_ID + ".");
        }
        if (new HashSet<>(ids).size() != ids.size()) {
            throw Api.invalid("El lote no puede repetir la misma ficha.");
        }
        return List.copyOf(ids);
    }

    private List<Integer> batchIds(UUID jobId) {
        JsonNode stored = db.one("SELECT batch_ids FROM import_job WHERE id=?",
                (row, n) -> db.node(row, "batch_ids"), jobId);
        if (stored == null || !stored.isArray()) return List.of();
        var ids = new ArrayList<Integer>(stored.size());
        stored.forEach(node -> ids.add(node.asInt()));
        return List.copyOf(ids);
    }

    Job latest() {
        return db.one("SELECT * FROM import_job ORDER BY created_at DESC LIMIT 1", this::jobRow);
    }

    @Scheduled(fixedDelay = 600, initialDelay = 800)
    void processQueue() {
        Job job = db.write(null, () -> db.one("""
                UPDATE import_job SET state='RUNNING' WHERE id=(
                  SELECT id FROM import_job WHERE state='QUEUED' ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING *
                """, this::jobRow));
        if (job == null) return;
        var errors = new ArrayList<String>();
        int[] processed = {0};
        try {
            switch (job.mode()) {
                case STARTER -> {
                    List<Integer> ids = db.sql.query("""
                            SELECT id FROM problem WHERE starter AND checked_at IS NULL
                            ORDER BY (id=595) DESC,id
                            """, (r, n) -> r.getInt(1));
                    importProblems(job, ids, errors, processed, false);
                }
                case PROBLEM -> importProblems(job, List.of(job.target()), errors, processed, true);
                case BATCH -> importBatch(job, batchIds(job.id()), errors, processed);
                case CATALOG, VOLUME -> {
                    var discovered = new HashSet<Integer>();
                    for (Volume volume : volumes()) {
                        if (job.target() != null && job.target() != volume.number()) continue;
                        try {
                            List<Integer> ids = discoverVolume(volume);
                            if (job.mode() == Mode.VOLUME) importProblems(job, ids, errors, processed, false);
                            else {
                                discovered.addAll(ids);
                                processed[0] = discovered.size();
                            }
                        } catch (SourceLimit e) {
                            throw e;
                        } catch (IOException e) {
                            errors.add("Volumen " + volume.number() + ": " + e.getMessage());
                        }
                        update(job.id(), processed[0], errors, "RUNNING");
                    }
                    if (processed[0] == 0 && errors.isEmpty()) errors.add("No se encontró el volumen solicitado.");
                    if (job.mode() == Mode.CATALOG && errors.isEmpty()) indexCategories(discovered);
                }
            }
        } catch (IOException e) {
            errors.add(e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (RuntimeException e) {
            errors.add("No se pudo completar la importación. Los datos anteriores se conservan.");
        }
        String state = errors.isEmpty() ? "DONE" : processed[0] > 0 ? "PARTIAL" : "FAILED";
        update(job.id(), processed[0], errors, state);
        LOG.info("importacion={} modo={} estado={} fichas={} errores={}",
                job.id(), job.mode(), state, processed[0], errors.size());
    }

    private void importProblems(Job job, List<Integer> ids, List<String> errors, int[] processed, boolean refresh)
            throws InterruptedException, SourceLimit {
        for (int id : ids) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                if (refresh || !Boolean.TRUE.equals(db.sql.queryForObject("""
                        SELECT EXISTS(SELECT 1 FROM problem WHERE id=? AND checked_at>now()-interval '12 hours')
                        """, Boolean.class, id))) importProblem(id, refresh);
                processed[0]++;
            } catch (SourceLimit e) {
                throw e;
            } catch (IOException | Api e) {
                errors.add("#" + id + ": " + e.getMessage());
            }
            update(job.id(), processed[0], errors, "RUNNING");
        }
    }

    /**
     * Lote revisable (R-204): procesa los ids explícitos en el orden de la petición.
     * «Preparada» exige correspondencia comprobable —fuente actual y muestra pública
     * de esa huella (salida y validación las impone el esquema)—, la misma semántica
     * que el inventario de cobertura (R-203). Las ya preparadas se omiten sin tocar
     * la red (reanudable e idempotente). {@code processed} cuenta preparadas u
     * omitidas; las incidencias quedan en {@code errors} como
     * {@code #<id> <CODIGO>: <detalle>}. Una ficha ya preparada (omitida
     * sin red) o recién preparada cuenta en {@code processed} y no genera
     * entrada en {@code errors}: el informe persistido no distingue ambas
     * (una entrada de éxito en {@code errors} rompería la regla del estado);
     * {@link #BATCH_SIN_MUESTRA_PUBLICA} y {@link #BATCH_FALLO_IMPORTACION}
     * sí generan entrada en {@code errors} y no cuentan.
     */
    private void importBatch(Job job, List<Integer> ids, List<String> errors, int[] processed)
            throws InterruptedException, SourceLimit {
        for (int id : ids) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            try {
                if (isPrepared(id)) {
                    processed[0]++;
                } else {
                    importProblem(id, false);
                    if (isPrepared(id)) {
                        processed[0]++;
                    } else {
                        errors.add("#" + id + " " + BATCH_SIN_MUESTRA_PUBLICA
                                + ": la ficha se importó sin muestra pública utilizable para la fuente vigente.");
                    }
                }
            } catch (SourceLimit e) {
                throw e;
            } catch (IOException | Api e) {
                errors.add("#" + id + " " + BATCH_FALLO_IMPORTACION + ": " + e.getMessage());
            }
            update(job.id(), processed[0], errors, "RUNNING");
        }
    }

    private boolean isPrepared(int id) {
        return Boolean.TRUE.equals(db.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM problem_source s JOIN test_case t
                    ON t.problem_id=s.problem_id AND t.source_version=s.fingerprint
                    WHERE s.problem_id=? AND s.current)
                """, Boolean.class, id));
    }

    private void update(UUID job, int processed, List<String> errors, String state) {
        db.sql.update("UPDATE import_job SET processed=?,errors=?::jsonb,state=? WHERE id=?",
                processed, db.encode(errors), state, job);
    }

    private List<Volume> volumes() throws IOException, InterruptedException {
        JsonNode entries = readJson(fetch(BASE.resolve("/ws/volume/"), true, false).body()).path("subcats");
        var volumes = new ArrayList<Volume>();
        var numbers = new HashSet<Integer>();
        if (!entries.isArray() || entries.isEmpty() || entries.size() > 200) {
            throw new IOException("El listado dinámico de volúmenes llegó incompleto.");
        }
        for (JsonNode row : entries) {
            int id = row.path("id").asInt(-1);
            int count = row.path("numOfProblems").asInt(-1);
            int number = row.path("name").asInt(-1);
            if (id < 1 || number < 1 || number > 9999 || count < 1 || count > 100 || !numbers.add(number)) {
                throw new IOException("El sitio cambió el formato de los volúmenes.");
            }
            volumes.add(new Volume(id, number, count));
        }
        return volumes;
    }

    private List<Integer> discoverVolume(Volume volume) throws IOException, InterruptedException {
        // Rutas trazadas a wsurl.js, problemsinfo.js e url.js del sitio. El id interno viene de /ws/volume/.
        URI uri = BASE.resolve("/ws/volume/" + volume.internalId() + "/problems/");
        Listing listing = readListing(uri, volume.count());
        if (listing.items().keySet().stream().anyMatch(id -> id / 100 != volume.number())) {
            throw new IOException("El listado contiene IDs de otro volumen.");
        }
        db.write(null, () -> {
            listing.items().forEach((id, item) -> {
                ObjectNode stats = db.json.createObjectNode().put("observedAt", listing.observedAt().toString());
                for (String key : List.of("ac", "totalSubs", "dacu", "totalUsers")) {
                    if (item.path(key).isIntegralNumber() && item.path(key).longValue() >= 0) stats.set(key, item.get(key));
                }
                // Una consulta incompleta no sustituye los contadores ni su fecha por separado.
                db.sql.update("""
                        INSERT INTO problem(id,title,stats) VALUES (?,?,?::jsonb)
                        ON CONFLICT(id) DO UPDATE SET personal_only=false,
                             stats=CASE WHEN jsonb_exists_all(excluded.stats, ARRAY(
                                 SELECT key FROM jsonb_object_keys(
                                     CASE WHEN jsonb_typeof(problem.stats)='object' THEN problem.stats END
                                 ) AS previous(key) WHERE key<>'observedAt'
                             )) THEN excluded.stats ELSE problem.stats END,
                             title=CASE WHEN problem.checked_at IS NULL THEN excluded.title ELSE problem.title END
                        """, id, item.path("title").asText().strip(), db.encode(stats));
            });
            return null;
        });
        return List.copyOf(listing.items().keySet());
    }

    private Listing readListing(URI uri, int expectedCount) throws IOException, InterruptedException {
        String basePath = uri.getPath().replaceFirst("/$", "");
        Set<URI> visited = new HashSet<>();
        var items = new LinkedHashMap<Integer, JsonNode>();
        OffsetDateTime consultedAt = null;
        while (uri != null) {
            if (visited.size() >= 20 || !visited.add(uri) || uri.getPath() == null
                    || !uri.getPath().replaceFirst("/$", "").equals(basePath)) {
                throw new IOException("Paginación del listado incompleta.");
            }
            Download page = fetch(uri, true, false);
            if (consultedAt == null || page.at().isBefore(consultedAt)) consultedAt = page.at();
            JsonNode response = readJson(page.body());
            JsonNode rows = response.path("problem");
            if (rows.isObject()) rows = db.json.createArrayNode().add(rows);
            if (!rows.isArray() || rows.isEmpty()) throw new IOException("El sitio devolvió una página sin problemas.");
            for (JsonNode item : rows) {
                int id = item.path("num").asInt(-1);
                String title = item.path("title").asText("").strip();
                if (id < 100 || id > 999999 || title.isBlank() || title.length() > 300) {
                    throw new IOException("El sitio devolvió una ficha incompleta.");
                }
                items.put(id, item);
            }
            String next = response.path("nextLink").asText("");
            uri = next.isBlank() ? null : safeResolve(uri, next);
        }
        if (items.size() != expectedCount) throw new IOException("El número de fichas no coincide con el listado.");
        return new Listing(items, consultedAt);
    }

    private void indexCategories(Set<Integer> discovered) throws IOException, InterruptedException {
        Download roots = fetch(BASE.resolve("/ws/cat/"), true, false);
        CategoryNode programming = categories(readJson(roots.body()).path("subcats")).stream()
                .filter(node -> node.category().name().equals("Programación")).findFirst()
                .orElseThrow(() -> new IOException("No se encontró la rama de categorías de Programación."));
        OffsetDateTime observed = roots.at();
        var pending = new ArrayDeque<CategoryNode>();
        pending.add(programming);
        Set<Integer> visited = new HashSet<>();
        Map<Integer, List<CatalogTopics.Category>> membership = new LinkedHashMap<>();
        while (!pending.isEmpty()) {
            CategoryNode node = pending.removeFirst();
            int internalId = node.category().id();
            if (visited.size() >= 250 || !visited.add(internalId)) throw new IOException("La jerarquía de categorías no es válida.");
            String path = "/ws/cat/" + internalId;
            if (node.total() > node.direct()) {
                Download branch = fetch(BASE.resolve(path + "/?md=1"), true, false);
                var children = categories(readJson(branch.body()).path("subcats"));
                if (children.isEmpty()) throw new IOException("La categoría " + node.category().name() + " llegó incompleta.");
                pending.addAll(children);
                if (branch.at().isBefore(observed)) observed = branch.at();
            }
            if (node.direct() > 0) {
                Listing listing = readListing(BASE.resolve(path + "/problems"), node.direct());
                listing.items().keySet().forEach(id -> membership.computeIfAbsent(id, ignored -> new ArrayList<>()).add(node.category()));
                if (listing.observedAt().isBefore(observed)) observed = listing.observedAt();
            }
        }
        if (membership.isEmpty() || membership.size() != programming.total() || !discovered.containsAll(membership.keySet())) {
            throw new IOException("Las categorías y los volúmenes no coinciden. Se conserva el índice temático anterior.");
        }

        Map<Integer, CatalogTopics.StatementEstimate> estimates;
        try (var stream = new ClassPathResource("catalogo-estimaciones-enunciado.json").getInputStream()) {
            estimates = db.json.readValue(stream, new TypeReference<>() {});
        }
        var updates = new ArrayList<Object[]>(discovered.size());
        for (int id : discovered) {
            var metadata = CatalogTopics.from(membership.getOrDefault(id, List.of()), observed, estimates.get(id));
            updates.add(new Object[]{db.encode(metadata), id});
        }
        // Solo una captura completa sustituye las categorías previas.
        db.write(null, () -> {
            db.sql.batchUpdate("UPDATE problem SET catalog_topics=?::jsonb WHERE id=?", updates);
            return null;
        });
    }

    private List<CategoryNode> categories(JsonNode data) throws IOException {
        if (data.isObject()) data = db.json.createArrayNode().add(data);
        if (!data.isArray() || data.size() > 250) throw new IOException("El sitio cambió el formato de las categorías.");
        var nodes = new ArrayList<CategoryNode>();
        for (JsonNode item : data) {
            int id = item.path("id").asInt(-1);
            String name = item.path("name").asText("").strip();
            int direct = item.path("numOfProblems").asInt(-1);
            int total = item.path("numOfAllProblems").asInt(-1);
            if (id < 1 || name.isBlank() || name.length() > Catalog.MAX_CONCEPT_LENGTH
                    || direct < 0 || total < direct || total > 20000) {
                throw new IOException("La fuente devolvió metadatos de categoría incompletos.");
            }
            nodes.add(new CategoryNode(new CatalogTopics.Category(id, name), direct, total));
        }
        return nodes;
    }

    private void importProblem(int id, boolean refresh) throws IOException, InterruptedException {
        URI url = URI.create(Catalog.statement(id));
        Download statement = fetch(url, false, refresh);
        var document = Jsoup.parse(utf8(statement.body()), url.toString());
        Element content = document.selectFirst("#exercise");
        Element title = document.selectFirst("#content h1");
        if (content == null || title == null || title.text().isBlank() || content.select("h2").size() < 2) {
            throw new IOException("El enunciado no está completo.");
        }
        Element download = document.selectFirst("#content a[title=Descargar el ejemplo][href]");
        URI archive = download == null ? null : safeResolve(url, download.attr("href"));
        if (archive != null && (!ARCHIVE.matcher(archive.getPath()).matches() || archive.getRawQuery() != null)) {
            throw new IOException("El enlace de descarga no tiene el formato permitido.");
        }
        boolean hadSample = Boolean.TRUE.equals(db.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM test_case WHERE problem_id=? AND origin='PUBLIC')
                """, Boolean.class, id));
        if (archive == null && hadSample) throw new IOException("No aparece el ZIP anterior. Se conserva la ficha.");
        Sample sample = archive == null ? null : archive(fetch(archive, true, refresh).body());
        JsonNode seed = db.one("SELECT pedagogy FROM problem WHERE id=?", (row, n) -> db.node(row, "pedagogy"), id);
        var meta = db.json.createObjectNode();
        meta.put("url", url.toString());
        meta.put("title", title.text());
        meta.put("statementHash", Db.hash(content.html()));
        meta.put("limits", content.select(".limits small").eachText().stream().reduce((a, b) -> a + " · " + b).orElse(""));
        if (sample != null) {
            meta.put("sampleUrl", archive.toString());
            meta.put("sampleHash", sample.hash());
        }
        if (seed == null || refresh) addOptionalMetadata(id, meta, refresh);
        // La autoría inicial solo sirve de respaldo; una consulta opcional fallida no rebaja la atribución.
        var fallback = db.json.createObjectNode();
        if (seed != null && seed.hasNonNull("author")) fallback.set("author", seed.get("author"));
        String fallbackMetadata = db.encode(fallback);
        String metadata = db.encode(meta);

        // Evita que cambios de caché, de estadísticas o de categorías invaliden las muestras.
        String version = Db.hash(title.text() + "\n" + meta.path("statementHash").asText() + "\n"
                + meta.path("sampleHash").asText() + "\n" + meta.path("sampleUrl").asText());
        db.write(null, () -> {
            db.sql.update("""
                    INSERT INTO problem(id,title,checked_at) VALUES (?,?,?)
                    ON CONFLICT(id) DO UPDATE SET title=excluded.title,checked_at=excluded.checked_at,personal_only=false
                    """, id, title.text(), statement.at());
            db.sql.update("UPDATE problem_source SET current=false WHERE problem_id=? AND current AND fingerprint<>?", id, version);
            db.sql.update("""
                    INSERT INTO problem_source(problem_id,fingerprint,current,metadata)
                    VALUES (?,?,true,?::jsonb || ?::jsonb)
                    ON CONFLICT(problem_id,fingerprint) DO UPDATE SET current=true,
                         metadata=?::jsonb || problem_source.metadata || ?::jsonb
                    """, id, version, fallbackMetadata, metadata, fallbackMetadata, metadata);
            if (seed != null && sample != null && sample.hash().equals(seed.path("hash").asText())) {
                db.sql.update("""
                        UPDATE problem SET reviewed_source=? WHERE id=? AND reviewed_source IS NULL
                        AND (SELECT count(*) FROM problem_source WHERE problem_id=?)=1
                        """, version, id, id);
            }
            if (sample != null) {
                db.sql.update("""
                        INSERT INTO test_case(problem_id,origin,name,stdin,expected,source_version,validation)
                        VALUES (?,'PUBLIC','Muestra pública',?,?,?,'ZIP oficial, sample.in y sample.out en UTF-8.')
                        ON CONFLICT DO NOTHING
                        """, id, sample.stdin(), sample.expected(), version);
            }
            return null;
        });
    }

    void addOptionalMetadata(int id, ObjectNode meta, boolean refresh) throws InterruptedException, SourceLimit {
        try {
            URI credits = baseUri.resolve("/problem/credits.php?id=" + id);
            var html = Jsoup.parse(utf8(fetch(credits, false, refresh).body()));
            for (Element link : html.select("#credits b + a")) {
                var label = link.previousElementSibling().text().strip().toLowerCase(Locale.ROOT);
                label = label.replaceFirst(":$", "").strip();
                if (AUTHOR_LABELS.contains(label) && !link.text().isBlank()) {
                    meta.put("author", link.text());
                    break;
                }
            }
        } catch (SourceLimit e) {
            throw e;
        } catch (IOException ignored) {
            // Las fichas sin autor verificado se muestran con ese campo desconocido.
        }
        try {
            JsonNode cats = readJson(fetch(baseUri.resolve("/ws/problem/" + id + "/cat"), true, refresh).body()).path("category");
            if (cats.isObject()) cats = db.json.createArrayNode().add(cats);
            if (cats.isArray() && !cats.isEmpty() && cats.size() <= 40) {
                var names = db.json.createArrayNode();
                for (JsonNode cat : cats) {
                    String name = cat.path("name").textValue();
                    if (name == null || name.isBlank() || name.length() > 150) {
                        throw new IOException("La ficha devolvió categorías incompletas.");
                    }
                    names.add(name);
                }
                meta.set("categories", names);
            }
        } catch (SourceLimit e) {
            throw e;
        } catch (IOException ignored) {
            // Las categorías de la web son opcionales y distintas de las etiquetas pedagógicas.
        }
    }

    Download fetch(URI uri, boolean cache, boolean refresh) throws IOException, InterruptedException {
        if (allowLoopbackForTests) {
            if (!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost())
                    || uri.getPort() != baseUri.getPort()) {
                throw new IOException("Destino de pruebas fuera del servidor simulado en loopback.");
            }
        } else {
            verifyDestination(uri);
        }
        Cached previous = cache ? db.one("SELECT etag,last_modified,body,fetched_at FROM source_cache WHERE uri=?",
                (r, n) -> new Cached(r.getString(1), r.getString(2), r.getBytes(3), r.getObject(4, OffsetDateTime.class)),
                uri.toString()) : null;
        if (!refresh && previous != null && previous.at().isAfter(OffsetDateTime.now().minusHours(6))) {
            return new Download(previous.body(), previous.at());
        }
        var request = HttpRequest.newBuilder(uri).header("User-Agent", "Algora/0.1 (uso local)");
        if (previous != null && previous.etag() != null) request.header("If-None-Match", previous.etag());
        if (previous != null && previous.modified() != null) request.header("If-Modified-Since", previous.modified());
        IOException failure = new IOException("No se pudo descargar desde Acepta el Reto.");
        for (int attempt = 0; attempt < 2; attempt++) {
            Thread.sleep(attempt == 0 ? 300 : 900);
            java.net.http.HttpResponse<byte[]> response;
            var quota = new JudgeRequestQuota(db);
            JudgePollStore.PollScopeState stopped = quota.activeScopeStop(Instant.now());
            if (stopped.stopped()) {
                throw new SourceLimit(stopped.httpStatus() != null ? stopped.httpStatus() : 429);
            }
            UUID ticket = UUID.randomUUID();
            int waits = 0;
            while (!quota.reserve(ticket, Instant.now(), true)) {
                JudgePollStore.PollScopeState currentStop = quota.activeScopeStop(Instant.now());
                if (currentStop.stopped()) {
                    throw new SourceLimit(currentStop.httpStatus() != null ? currentStop.httpStatus() : 429);
                }
                if (++waits > 100) throw new IOException("El acceso al juez está ocupado. Revisa la cuota local.");
                Thread.sleep(250);
            }
            try {
                response = Http.send(request.GET().build(), CAP, 9);
                int code = response.statusCode();
                if (code == 429 || code == 403) {
                    java.time.Duration retryAfter = code == 429 ? JudgeWsClient.parseRetryAfter(response.headers()) : null;
                    Instant until = (code == 429 && retryAfter != null && !retryAfter.isNegative() && !retryAfter.isZero())
                            ? Instant.now().plus(retryAfter)
                            : null;
                    quota.recordScopeStop(code, until, "El catálogo recibió HTTP " + code + " del origen oficial.");
                    throw new SourceLimit(code);
                }
            } catch (SourceLimit e) {
                throw e;
            } catch (IOException e) {
                continue;
            } finally {
                quota.finish(ticket, Instant.now(), JudgePoller.DEFAULT_MIN_INTERVAL, shareWsInterval);
            }
            int code = response.statusCode();
            if (code >= 500) continue;
            if (code != 200 && (code != 304 || previous == null)) throw new IOException("La fuente respondió HTTP " + code + ".");
            byte[] body = code == 304 ? previous.body() : response.body();
            if (body.length == 0) throw new IOException("La fuente devolvió contenido vacío.");
            OffsetDateTime at = OffsetDateTime.now();
            if (cache) {
                db.sql.update("""
                        INSERT INTO source_cache(uri,etag,last_modified,body,fetched_at) VALUES (?,?,?,?,?)
                        ON CONFLICT(uri) DO UPDATE SET etag=excluded.etag,last_modified=excluded.last_modified,
                            body=excluded.body,fetched_at=excluded.fetched_at
                        """, uri.toString(), response.headers().firstValue("etag").orElse(code == 304 ? previous.etag() : null),
                        response.headers().firstValue("last-modified").orElse(code == 304 ? previous.modified() : null), body, at);
            }
            return new Download(body, at);
        }
        throw failure;
    }

    private static void verifyDestination(URI uri) throws IOException {
        String path = uri.getRawPath();
        if (!"https".equals(uri.getScheme()) || !"aceptaelreto.com".equals(uri.getHost()) || uri.getPort() != -1
                || uri.getUserInfo() != null || uri.getFragment() != null || path == null) {
            throw new IOException("El enlace no pertenece al origen oficial permitido.");
        }
        boolean statement = (path.equals("/problem/statement.php") || path.equals("/problem/credits.php"))
                && uri.getRawQuery() != null && PROBLEM.matcher(uri.getRawQuery()).matches();
        boolean categoryIndex = path.equals("/ws/cat/") && uri.getRawQuery() == null
                || path.matches("/ws/cat/[1-9][0-9]*/") && "md=1".equals(uri.getRawQuery())
                || path.matches("/ws/cat/[1-9][0-9]*/problems/?");
        boolean internal = path.equals("/ws/volume/") || VOLUME.matcher(path).matches() || categoryIndex
                || path.matches("/ws/problem/[1-9][0-9]{2,5}/cat");
        if (!statement && !internal && !ARCHIVE.matcher(path).matches()) throw new IOException("Ruta oficial no admitida.");
        for (InetAddress ip : InetAddress.getAllByName(uri.getHost())) {
            byte[] bytes = ip.getAddress();
            boolean localIpv6 = bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
            boolean carrierNat = bytes.length == 4 && bytes[0] == 100 && (bytes[1] & 0xc0) == 0x40;
            if (ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isAnyLocalAddress()
                    || ip.isMulticastAddress() || localIpv6 || carrierNat) throw new IOException("El origen resuelve a una red no pública.");
        }
    }

    private static URI safeResolve(URI base, String link) throws IOException {
        try {
            return base.resolve(link);
        } catch (IllegalArgumentException e) {
            throw new IOException("La fuente devolvió un enlace inválido.");
        }
    }

    static int problemId(String input) {
        try {
            URI uri = URI.create(input == null ? "" : input.strip());
            var id = PROBLEM.matcher(uri.getRawQuery() == null ? "" : uri.getRawQuery());
            if ("https".equals(uri.getScheme()) && "aceptaelreto.com".equals(uri.getHost()) && uri.getPort() == -1
                    && uri.getUserInfo() == null && uri.getFragment() == null && "/problem/statement.php".equals(uri.getRawPath())
                    && id.matches()) return Integer.parseInt(id.group(1));
        } catch (IllegalArgumentException ignored) {
            // Se informa del formato esperado sin reflejar el contenido recibido.
        }
        throw Api.invalid("Pega un enlace oficial del enunciado, como https://aceptaelreto.com/problem/statement.php?id=595.");
    }

    static Sample archive(byte[] body) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(body))) {
            int count = 0;
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                if (++count > 8) throw new IOException("El ZIP contiene demasiadas entradas.");
                byte[] bytes = zip.readNBytes(65537);
                if (bytes.length > 65536) throw new IOException("La muestra supera 64 KiB.");
                String name = entry.getName();
                if (name.equals("sample.in") || name.equals("sample.out")) {
                    if (entry.isDirectory() || files.containsKey(name)) throw new IOException("El ZIP no tiene un par de muestras único.");
                    String text = utf8(bytes);
                    if (text.indexOf('\0') >= 0) throw new IOException("La muestra contiene bytes nulos.");
                    files.put(name, text);
                }
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("El ZIP no tiene la estructura esperada.");
        }
        if (files.size() != 2) throw new IOException("Falta sample.in o sample.out en el ZIP.");
        return new Sample(files.get("sample.in"), files.get("sample.out"),
                Db.hash(files.get("sample.in") + "\0" + files.get("sample.out")));
    }

    private JsonNode readJson(byte[] bytes) throws IOException {
        return db.json.readTree(bytes);
    }

    private static String utf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    private Job jobRow(java.sql.ResultSet row, int ignored) throws java.sql.SQLException {
        return new Job(row.getObject("id", UUID.class), Mode.valueOf(row.getString("mode")),
                row.getObject("target", Integer.class), row.getString("state"), row.getInt("processed"),
                db.node(row, "errors"), row.getObject("created_at", OffsetDateTime.class));
    }
}
