package org.ohdsi.webapi.dataaccess;

import com.fasterxml.jackson.core.JsonGenerator;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Read-only access to OMOP CDM data for users holding the DATA_ACCESS
 * permission and READ access to the source. PostgreSQL only. Database logins
 * for maintenance jobs (Achilles, DQD) need DB_MAINTENANCE instead.
 *
 * Data endpoints stream their JSON straight from the database, gzip-compressed
 * when the client accepts it: queries run on a read-only connection that reads
 * results FETCH_SIZE rows at a time, so a large response is never held in
 * memory. Tables are sent as {"columns": [...], "rows": [[...], ...]}, and
 * dates as ISO-8601 strings ("2020-01-31", "2020-01-31T13:45").
 *
 * Every request returning person-level data is written to the
 * "org.ohdsi.webapi.dataaccess.audit" logger, and each user may run at most
 * data-access.max-concurrent-requests-per-user of them at once (default 4),
 * with at most data-access.max-concurrent-requests in total (default 32).
 * Requests over either limit get 429 Too Many Requests.
 */
@AutoConfiguration
@RestController
@RequestMapping("/data-access")
public class DataAccessPlugin implements DisposableBean {

    private static final Logger LOG = LoggerFactory.getLogger(DataAccessPlugin.class);
    static final Logger AUDIT = LoggerFactory.getLogger("org.ohdsi.webapi.dataaccess.audit");

    private static final int DEFAULT_LIMIT = 100_000;
    private static final int MAX_LIMIT = 250_000;
    private static final int MAX_CONCEPT_IDS = 10_000;
    private static final int MAX_PERSON_BATCH = 5_000;
    private static final int FETCH_SIZE = 10_000;
    private static final int QUERY_TIMEOUT_SECONDS = 60;
    private static final int PERSON_DATA_QUERY_TIMEOUT_SECONDS = 300;
    private static final long CLEANUP_INTERVAL_MINUTES = 15;


    // Strict allowlist of standard OMOP CDM, Vocabulary, and Results tables.
    private static final Set<String> CDM_TABLES = Set.of(
            "person", "observation_period", "visit_occurrence", "visit_detail",
            "condition_occurrence", "drug_exposure", "procedure_occurrence",
            "device_exposure", "measurement", "observation", "death",
            "note", "note_nlp", "specimen", "fact_relationship",
            "location", "care_site", "provider", "payer_plan_period",
            "cost", "drug_era", "dose_era", "condition_era",
            "episode", "episode_event", "metadata", "cdm_source"
    );

    private static final Set<String> VOCAB_TABLES = Set.of(
            "concept", "vocabulary", "domain", "concept_class",
            "concept_relationship", "relationship", "concept_synonym",
            "concept_ancestor", "source_to_concept_map", "drug_strength"
    );

    private static final Set<String> RESULTS_TABLES = Set.of(
            "cohort", "cohort_definition"
    );

    /*
     * CDM tables holding one person's data, in the order /person-data returns
     * them. All have a person_id column, except note_nlp, which is linked to
     * the person through note.
     */
    private static final List<String> PERSON_TABLES = List.of(
            "person", "observation_period", "visit_occurrence", "visit_detail",
            "condition_occurrence", "drug_exposure", "procedure_occurrence",
            "device_exposure", "measurement", "observation", "death",
            "note", "note_nlp", "specimen", "payer_plan_period",
            "drug_era", "dose_era", "condition_era", "episode"
    );

    /*
     * Server-controlled ORDER BY columns for every allowlisted table, so that
     * OFFSET/FETCH pagination is stable. Each entry is the table's key (or, for
     * tables without a single id column, the columns that identify a row) and
     * only uses columns present in both CDM v5.3 and v5.4.
     */
    private static final Map<String, String> ORDER_COLUMNS = Map.ofEntries(
            // CDM
            Map.entry("person", "person_id"),
            Map.entry("observation_period", "observation_period_id"),
            Map.entry("visit_occurrence", "visit_occurrence_id"),
            Map.entry("visit_detail", "visit_detail_id"),
            Map.entry("condition_occurrence", "condition_occurrence_id"),
            Map.entry("drug_exposure", "drug_exposure_id"),
            Map.entry("procedure_occurrence", "procedure_occurrence_id"),
            Map.entry("device_exposure", "device_exposure_id"),
            Map.entry("measurement", "measurement_id"),
            Map.entry("observation", "observation_id"),
            Map.entry("death", "person_id"),
            Map.entry("note", "note_id"),
            Map.entry("note_nlp", "note_nlp_id"),
            Map.entry("specimen", "specimen_id"),
            Map.entry("fact_relationship",
                    "domain_concept_id_1, fact_id_1, domain_concept_id_2, fact_id_2, relationship_concept_id"),
            Map.entry("location", "location_id"),
            Map.entry("care_site", "care_site_id"),
            Map.entry("provider", "provider_id"),
            Map.entry("payer_plan_period", "payer_plan_period_id"),
            Map.entry("cost", "cost_id"),
            Map.entry("drug_era", "drug_era_id"),
            Map.entry("dose_era", "dose_era_id"),
            Map.entry("condition_era", "condition_era_id"),
            Map.entry("episode", "episode_id"),
            Map.entry("episode_event", "episode_id, event_id, episode_event_field_concept_id"),
            Map.entry("metadata", "metadata_concept_id, metadata_type_concept_id, name, metadata_date"),
            Map.entry("cdm_source", "cdm_source_name, cdm_release_date"),
            // Vocabulary
            Map.entry("concept", "concept_id"),
            Map.entry("vocabulary", "vocabulary_id"),
            Map.entry("domain", "domain_id"),
            Map.entry("concept_class", "concept_class_id"),
            Map.entry("concept_relationship", "concept_id_1, concept_id_2, relationship_id"),
            Map.entry("relationship", "relationship_id"),
            Map.entry("concept_synonym", "concept_id, language_concept_id, concept_synonym_name"),
            Map.entry("concept_ancestor", "ancestor_concept_id, descendant_concept_id"),
            Map.entry("source_to_concept_map",
                    "source_vocabulary_id, source_code, target_concept_id, valid_start_date"),
            Map.entry("drug_strength", "drug_concept_id, ingredient_concept_id"),
            // Results
            Map.entry("cohort", "cohort_definition_id, subject_id, cohort_start_date, cohort_end_date"),
            Map.entry("cohort_definition", "cohort_definition_id")
    );

    /**
     * Body of POST /{sourceKey}/person-data.
     *
     * @param personIds    the persons to fetch, at most MAX_PERSON_BATCH
     * @param tables       optional subset of PERSON_TABLES; all of them when null or empty
     * @param conceptNames when true (the default), also return the names of every
     *                     concept id that appears in the returned rows
     */
    public record PersonDataRequest(List<Long> personIds, List<String> tables, Boolean conceptNames) {
    }

    @FunctionalInterface
    private interface ResponseBody {
        void write(TableResponseWriter writer) throws Exception;
    }

    @FunctionalInterface
    private interface JdbcWork<T> {
        T run(JdbcTemplate jdbc) throws Exception;
    }

    /** Work done under audit; returns the number of rows sent. */
    @FunctionalInterface
    private interface AuditedWork {
        long run() throws Exception;
    }

    /** A held concurrency slot, released on close. */
    private interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    private final ApplicationContext ctx;
    private final boolean arrowEnabled;
    private final int maxConcurrentPerUser;
    private final Semaphore globalPermits;
    private final Map<String, Semaphore> userPermits = new ConcurrentHashMap<>();
    private final DbCredentialIssuer.Settings dbCredentials;
    private final DbCredentialIssuer issuer = new DbCredentialIssuer(new SecureRandom());
    private final ScheduledExecutorService cleanup;

    public DataAccessPlugin(
            ApplicationContext ctx,
            @Value("${data-access.max-concurrent-requests-per-user:4}") int maxConcurrentPerUser,
            @Value("${data-access.max-concurrent-requests:32}") int maxConcurrent,
            @Value("${data-access.arrow-enabled:true}") boolean arrowEnabled,
            @Value("${data-access.db-credentials.enabled:true}") boolean dbCredentialsEnabled,
            @Value("${data-access.db-credentials.ttl-minutes:60}") int dbCredentialsTtlMinutes,
            @Value("${data-access.db-credentials.group-role:cdm_maintenance}") String dbCredentialsGroupRole,
            @Value("${data-access.db-credentials.connection-limit:16}") int dbCredentialsConnectionLimit,
            @Value("${data-access.db-credentials.public-host:}") String dbCredentialsPublicHost,
            @Value("${data-access.db-credentials.public-port:#{null}}") Integer dbCredentialsPublicPort,
            @Value("${data-access.db-credentials.sslmode:verify-full}") String dbCredentialsSslmode) {
        this.ctx = ctx;
        this.arrowEnabled = arrowEnabled && arrowWorks();
        this.maxConcurrentPerUser = maxConcurrentPerUser;
        this.globalPermits = new Semaphore(maxConcurrent);
        this.dbCredentials = new DbCredentialIssuer.Settings(dbCredentialsEnabled, dbCredentialsTtlMinutes,
                dbCredentialsGroupRole, dbCredentialsConnectionLimit, dbCredentialsPublicHost,
                dbCredentialsPublicPort, dbCredentialsSslmode);
        if (dbCredentialsEnabled) {
            this.cleanup = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread thread = new Thread(r, "data-access-db-credentials-cleanup");
                thread.setDaemon(true);
                return thread;
            });
            this.cleanup.scheduleWithFixedDelay(this::dropExpiredLogins,
                    CLEANUP_INTERVAL_MINUTES, CLEANUP_INTERVAL_MINUTES, TimeUnit.MINUTES);
            LOG.info("WebAPI Data Access: database logins enabled (valid {} min for new connections, group role {}).",
                    dbCredentialsTtlMinutes, dbCredentialsGroupRole);
        } else {
            this.cleanup = null;
        }
    }

    @Override
    public void destroy() {
        if (cleanup != null) {
            cleanup.shutdownNow();
        }
    }

    /**
     * List the sources the authenticated user can read through this plugin:
     * the ones that pass the same hasSourceAccess(sourceKey, READ) check as
     * the data endpoints below, with their CDM, vocabulary and results schemas.
     *
     * Open to DATA_ACCESS (downloads) and to DB_MAINTENANCE (database logins),
     * so a nightly maintenance job can find every source it has READ on.
     * Listing gives no data: each source's endpoints keep their own checks.
     *
     * SourceService.getSources() returns every source, unfiltered, so each one
     * is checked here against the user's source grants.
     */
    @GetMapping("/sources")
    @PreAuthorize("isPermitted('DATA_ACCESS') or isPermitted('" + DB_MAINTENANCE + "')")
    public List<Map<String, Object>> listAuthorizedSources() throws Exception {
        Object sourceService = getSourceService();
        Iterable<?> allSources = (Iterable<?>) sourceService.getClass()
                .getMethod("getSources")
                .invoke(sourceService);

        List<Map<String, Object>> result = new ArrayList<>();
        if (allSources != null) {
            for (Object source : allSources) {
                String sourceKey = (String) source.getClass().getMethod("getSourceKey").invoke(source);
                if (!hasSourceReadAccess(sourceKey)) {
                    continue;
                }
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("sourceKey", sourceKey);
                info.put("sourceName", source.getClass().getMethod("getSourceName").invoke(source));
                String cdmSchema = getSchemaOrNull(source, "CDM");
                String vocabSchema = getSchemaOrNull(source, "Vocabulary");
                info.put("cdmSchema", cdmSchema);
                info.put("vocabSchema", vocabSchema == null ? cdmSchema : vocabSchema);
                info.put("resultsSchema", getSchemaOrNull(source, "Results"));
                result.add(info);
            }
        }
        return result;
    }

    /**
     * List allowlisted tables that actually exist in the configured schemas
     * for a source. Authorization is checked before querying database metadata.
     */
    @GetMapping("/{sourceKey}/tables")
    @PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)")
    public Map<String, List<String>> listAvailableTables(
            @PathVariable("sourceKey") String sourceKey) throws Exception {

        Object source = findSource(getSourceService(), sourceKey);

        String cdmSchema = getSchemaOrNull(source, "CDM");
        String vocabularySchema = getSchemaOrNull(source, "Vocabulary");
        String resultsSchema = getSchemaOrNull(source, "Results");

        return withReadOnlyConnection(source, 0, QUERY_TIMEOUT_SECONDS, jdbc -> {
            Map<String, List<String>> result = new LinkedHashMap<>();
            result.put("cdm", findExistingAllowedTables(jdbc, cdmSchema, CDM_TABLES));
            result.put("vocabulary", findExistingAllowedTables(jdbc, vocabularySchema, VOCAB_TABLES));
            result.put("results", findExistingAllowedTables(jdbc, resultsSchema, RESULTS_TABLES));
            return result;
        });
    }

    /**
     * Fetch one page of an allowlisted table, ordered by its key columns.
     * Meant for shared tables (vocabulary, care sites, ...); use /person-data
     * for person-level data.
     *
     * Response: {"columns": [...], "rows": [[...], ...]}
     */
    @GetMapping("/{sourceKey}/tables/{tableName}")
    @PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)")
    public void fetchTable(
            @PathVariable("sourceKey") String sourceKey,
            @PathVariable("tableName") String tableName,
            @RequestParam(name = "limit", required = false) Integer limit,
            @RequestParam(name = "offset", required = false) Integer offset,
            HttpServletRequest request,
            HttpServletResponse response) throws Exception {

        String normalizedTable = tableName.trim().toLowerCase(Locale.ROOT);
        String daimonType = resolveDaimonForTable(normalizedTable);
        Object source = findSource(getSourceService(), sourceKey);
        String schema = getSchema(source, daimonType);

        int safeLimit = (limit != null && limit > 0)
                ? Math.min(limit, MAX_LIMIT)
                : DEFAULT_LIMIT;
        int safeOffset = (offset != null && offset >= 0) ? offset : 0;

        String sql = String.format(
                "SELECT * FROM %s.%s ORDER BY %s OFFSET %d ROWS FETCH NEXT %d ROWS ONLY",
                schema, normalizedTable, ORDER_COLUMNS.get(normalizedTable), safeOffset, safeLimit
        );

        boolean arrow = useArrow(request);
        String details = String.format("table=%s offset=%d limit=%d format=%s",
                normalizedTable, safeOffset, safeLimit, formatName(arrow));
        audited("table", sourceKey, details, () ->
                withReadOnlyConnection(source, safeLimit, QUERY_TIMEOUT_SECONDS, jdbc -> {
                    long[] rows = {0};
                    streamTables(request, response, arrow, writer ->
                            rows[0] = query(jdbc, sql, ps -> { }, rs -> writer.writeOnlyTable(normalizedTable, rs)));
                    return rows[0];
                }));
    }

    /**
     * List person ids, sorted: every person in the CDM, or, with cohortId,
     * the members of that generated cohort on this source.
     *
     * Response: [1, 2, 3, ...]
     */
    @GetMapping("/{sourceKey}/person-ids")
    @PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)")
    public void listPersonIds(
            @PathVariable("sourceKey") String sourceKey,
            @RequestParam(name = "cohortId", required = false) Long cohortId,
            HttpServletRequest request,
            HttpServletResponse response) throws Exception {

        Object source = findSource(getSourceService(), sourceKey);

        String sql;
        PreparedStatementSetter params;
        if (cohortId == null) {
            sql = String.format("SELECT person_id FROM %s.person ORDER BY person_id",
                    getSchema(source, "CDM"));
            params = ps -> { };
        } else {
            sql = String.format(
                    "SELECT DISTINCT subject_id FROM %s.cohort " +
                    "WHERE cohort_definition_id = ? ORDER BY subject_id",
                    getSchema(source, "Results"));
            params = ps -> ps.setLong(1, cohortId);
        }

        String details = (cohortId == null ? "cohort=all" : "cohort=" + cohortId) + " format=json";
        audited("person-ids", sourceKey, details, () ->
                withReadOnlyConnection(source, 0, PERSON_DATA_QUERY_TIMEOUT_SECONDS, jdbc -> {
                    long[] rows = {0};
                    streamJsonOnly(request, response, json -> {
                        json.writeStartArray();
                        jdbc.query(sql, params, (ResultSet rs) -> {
                            try {
                                json.writeNumber(rs.getLong(1));
                                rows[0]++;
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        });
                        json.writeEndArray();
                    });
                    return rows[0];
                }));
    }

    /**
     * How many persons the source holds, and how many each cohort generated on
     * this source holds (counted in the Results schema's cohort table). Counts
     * only, no person-level data. A cohort never generated on this source is
     * absent; with no cohort table, the list is empty.
     *
     * Response: {"persons": 120000, "cohorts": [{"id": 42, "persons": 1284}, ...]}
     */
    @GetMapping("/{sourceKey}/cohort-counts")
    @PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)")
    public Map<String, Object> countCohortPersons(
            @PathVariable("sourceKey") String sourceKey) throws Exception {

        Object source = findSource(getSourceService(), sourceKey);
        String cdmSchema = getSchema(source, "CDM");
        String resultsSchema = getSchemaOrNull(source, "Results");

        Map<String, Object> result = new LinkedHashMap<>();
        audited("cohort-counts", sourceKey, "format=json", () ->
                withReadOnlyConnection(source, 0, PERSON_DATA_QUERY_TIMEOUT_SECONDS, jdbc -> {
                    result.put("persons", jdbc.queryForObject(
                            String.format("SELECT COUNT(*) FROM %s.person", cdmSchema), Long.class));
                    List<Map<String, Object>> cohorts = new ArrayList<>();
                    if (resultsSchema != null
                            && !findExistingAllowedTables(jdbc, resultsSchema, Set.of("cohort")).isEmpty()) {
                        jdbc.query(String.format(
                                "SELECT cohort_definition_id, COUNT(DISTINCT subject_id) FROM %s.cohort " +
                                "GROUP BY cohort_definition_id ORDER BY cohort_definition_id",
                                resultsSchema), (RowCallbackHandler) rs -> {
                            Map<String, Object> cohort = new LinkedHashMap<>();
                            cohort.put("id", rs.getLong(1));
                            cohort.put("persons", rs.getLong(2));
                            cohorts.add(cohort);
                        });
                    }
                    result.put("cohorts", cohorts);
                    return (long) cohorts.size();
                }));
        return result;
    }

    /**
     * Fetch every person-level CDM row for a batch of persons, plus the names
     * of the concepts those rows reference. Tables missing from the CDM
     * (for example episode on CDM v5.3) are skipped. The response is flushed
     * after each table, so a client sees data arriving while the batch runs.
     *
     * Response:
     * {
     *   "tables":   {"person": {"columns": [...], "rows": [[...]]}, "measurement": {...}, ...},
     *   "concepts": {"8507": "MALE", ...}
     * }
     */
    @PostMapping("/{sourceKey}/person-data")
    @PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)")
    public void fetchPersonData(
            @PathVariable("sourceKey") String sourceKey,
            @RequestBody PersonDataRequest body,
            HttpServletRequest request,
            HttpServletResponse response) throws Exception {

        if (body == null || body.personIds() == null || body.personIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "personIds must not be empty.");
        }

        LinkedHashSet<Long> uniqueIds = new LinkedHashSet<>();
        for (Long id : body.personIds()) {
            if (id == null || id < 1) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "personIds must be positive integers.");
            }
            uniqueIds.add(id);
        }
        if (uniqueIds.size() > MAX_PERSON_BATCH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A maximum of " + MAX_PERSON_BATCH + " person ids is allowed per request.");
        }

        List<String> requestedTables = PERSON_TABLES;
        if (body.tables() != null && !body.tables().isEmpty()) {
            Set<String> wanted = new HashSet<>();
            for (String table : body.tables()) {
                String normalized = table == null ? "" : table.trim().toLowerCase(Locale.ROOT);
                if (!PERSON_TABLES.contains(normalized)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Not a person-level table: " + table);
                }
                wanted.add(normalized);
            }
            requestedTables = PERSON_TABLES.stream().filter(wanted::contains).toList();
        }

        Object source = findSource(getSourceService(), sourceKey);
        String cdmSchema = getSchema(source, "CDM");
        boolean includeConceptNames = body.conceptNames() == null || body.conceptNames();
        String vocabularySchema = includeConceptNames ? getSchema(source, "Vocabulary") : null;

        Long[] personIds = uniqueIds.toArray(new Long[0]);
        List<String> candidateTables = requestedTables;
        boolean arrow = useArrow(request);
        String details = String.format("persons=%d tables=%s format=%s", personIds.length,
                candidateTables.size() == PERSON_TABLES.size() ? "all" : String.join(",", candidateTables),
                formatName(arrow));

        audited("person-data", sourceKey, details, () ->
                withReadOnlyConnection(source, 0, PERSON_DATA_QUERY_TIMEOUT_SECONDS, jdbc -> {
                    Set<String> existing = new HashSet<>(
                            findExistingAllowedTables(jdbc, cdmSchema, Set.copyOf(candidateTables)));
                    List<String> tables = candidateTables.stream().filter(existing::contains).toList();

                    PreparedStatementSetter bindPersonIds =
                            ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", personIds));
                    Set<Long> conceptIds = includeConceptNames ? new HashSet<>() : null;
                    long[] rows = {0};

                    streamTables(request, response, arrow, writer -> {
                        writer.startTables();
                        for (String table : tables) {
                            String sql = "note_nlp".equals(table)
                                    ? String.format(
                                            "SELECT nlp.*, n.person_id FROM %s.note_nlp nlp " +
                                            "JOIN %s.note n ON n.note_id = nlp.note_id " +
                                            "WHERE n.person_id = ANY(?)",
                                            cdmSchema, cdmSchema)
                                    : String.format("SELECT * FROM %s.%s WHERE person_id = ANY(?)",
                                            cdmSchema, table);
                            rows[0] += query(jdbc, sql, bindPersonIds,
                                    rs -> writer.writeTable(table, rs, conceptIds));
                            writer.flush();
                        }
                        writer.endTables();

                        if (includeConceptNames && !conceptIds.isEmpty()) {
                            Long[] ids = conceptIds.toArray(new Long[0]);
                            query(jdbc,
                                    String.format(
                                            "SELECT concept_id, concept_name FROM %s.concept " +
                                            "WHERE concept_id = ANY(?)",
                                            vocabularySchema),
                                    ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", ids)),
                                    rs -> {
                                        writer.writeConcepts(rs);
                                        return 0L;
                                    });
                        }
                    });
                    return rows[0];
                }));
    }

    /**
     * Resolve concept IDs to names. Vocabulary only, so not audited.
     */
    @PostMapping("/{sourceKey}/concepts")
    @PreAuthorize("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)")
    public Map<Long, String> getConceptNames(
            @PathVariable("sourceKey") String sourceKey,
            @RequestBody List<Long> requestedConceptIds) throws Exception {

        if (requestedConceptIds == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Request body must be a JSON array of concept IDs.");
        }

        LinkedHashSet<Long> uniqueIds = new LinkedHashSet<>();
        for (Long id : requestedConceptIds) {
            if (id != null) {
                uniqueIds.add(id);
                if (uniqueIds.size() > MAX_CONCEPT_IDS) {
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "A maximum of " + MAX_CONCEPT_IDS + " concept IDs is allowed per request."
                    );
                }
            }
        }

        Map<Long, String> names = new LinkedHashMap<>();
        if (uniqueIds.isEmpty()) {
            return names;
        }

        Object source = findSource(getSourceService(), sourceKey);
        String schema = getSchema(source, "Vocabulary");
        Long[] ids = uniqueIds.toArray(new Long[0]);

        return withReadOnlyConnection(source, ids.length, QUERY_TIMEOUT_SECONDS, jdbc -> {
            jdbc.query(
                    String.format("SELECT concept_id, concept_name FROM %s.concept WHERE concept_id = ANY(?)",
                            schema),
                    ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", ids)),
                    (ResultSet rs) -> {
                        names.put(rs.getLong("concept_id"), rs.getString("concept_name"));
                    });
            return names;
        });
    }

    // ---------------------------------------------------------------- database logins

    /**
     * Permission for database logins. A single segment, like DATA_ACCESS, so
     * that only itself and '*' imply it (permissions match as colon-separated
     * wildcards). Deliberately separate from DATA_ACCESS.
     */
    static final String DB_MAINTENANCE = "DB_MAINTENANCE";

    /**
     * Issue a short-lived PostgreSQL login for this source, so that
     * DatabaseConnector (and the HADES packages using it) can run SQL with the
     * caller's WebAPI API key instead of a database password. Meant for
     * maintenance jobs (Achilles, DataQualityDashboard), usually run by a
     * service account: it needs the DB_MAINTENANCE permission, not DATA_ACCESS,
     * so neither permission implies the other. On by default: nobody holds
     * DB_MAINTENANCE until an administrator grants it.
     * data-access.db-credentials.enabled=false turns it off (404).
     *
     * The login is a role wda_<user>_<random>, member of the group role
     * data-access.db-credentials.group-role (which holds the grants), valid
     * for new connections for ttl-minutes; running sessions are not cut. Its
     * password is sent once, in this response, and kept nowhere.
     *
     * Response: {"host", "port", "database", "user", "password", "expiresAt",
     *            "cdmSchema", "vocabSchema", "resultsSchema", "sslmode"}
     */
    @PostMapping("/{sourceKey}/db-credentials")
    @PreAuthorize("isPermitted('" + DB_MAINTENANCE + "') and hasSourceAccess(#sourceKey, READ)")
    public Map<String, Object> issueDbCredentials(
            @PathVariable("sourceKey") String sourceKey,
            HttpServletResponse response) throws Exception {

        if (!dbCredentials.enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Database logins are not enabled on this WebAPI (data-access.db-credentials.enabled).");
        }
        Object source = findSource(getSourceService(), sourceKey);
        if (!isPostgresql(source)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Database logins are only available for PostgreSQL sources.");
        }
        String cdmSchema = getSchema(source, "CDM");
        String vocabSchema = getSchemaOrNull(source, "Vocabulary");
        String resultsSchema = getSchemaOrNull(source, "Results");
        String user = currentUser();

        Map<String, Object> result = new LinkedHashMap<>();
        audited("db-credentials", sourceKey, "ttl=" + dbCredentials.ttlMinutes() + "m", () -> {
            try (Connection connection = sourceDataSource(source).getConnection()) {
                DbCredentialIssuer.Endpoint endpoint = DbCredentialIssuer.endpoint(
                        connection.getMetaData().getURL(), connection.getCatalog(), dbCredentials);
                DbCredentialIssuer.Login login;
                try {
                    login = issuer.issue(connection, dbCredentials, user);
                } catch (SQLException e) {
                    // The details go to the log only; the caller gets what to fix.
                    LOG.warn("db-credentials: PostgreSQL refused to create a login for source {} as database user {} "
                            + "(SQLSTATE {}): {}", sourceKey, connection.getMetaData().getUserName(),
                            e.getSQLState(), e.getMessage());
                    throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                            loginFailureHint(e.getSQLState(), dbCredentials.groupRole()));
                }
                AUDIT.info("user={} action=db-credentials source={} role={} expiresAt={}",
                        user, sourceKey, login.role(), login.expiresAt());
                result.put("host", endpoint.host());
                result.put("port", endpoint.port());
                result.put("database", endpoint.database());
                result.put("user", login.role());
                result.put("password", login.password());
                result.put("expiresAt", login.expiresAt().toString());
                result.put("cdmSchema", cdmSchema);
                result.put("vocabSchema", vocabSchema == null ? cdmSchema : vocabSchema);
                result.put("resultsSchema", resultsSchema);
                result.put("sslmode", dbCredentials.sslmode());
            }
            return 1L;
        });
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Pragma", "no-cache");
        return result;
    }

    /**
     * What to fix when PostgreSQL refuses to create a login, from its SQLSTATE.
     * It names no account or server: those are in WebAPI's log.
     */
    static String loginFailureHint(String sqlState, String groupRole) {
        String state = sqlState == null ? "unknown" : sqlState;
        String detail = switch (state) {
            case "42501" -> "WebAPI's database account for this source may not create logins: it needs CREATEROLE "
                    + "and ADMIN OPTION on " + groupRole + ". Run sql/cdm_maintenance_setup.sql with webapi= "
                    + "set to the user in this source's connection, which may differ from WebAPI's own.";
            case "42704" -> "The group role " + groupRole + " does not exist on this source's PostgreSQL server. "
                    + "Run sql/cdm_maintenance_setup.sql there.";
            case "25006" -> "This source's connection is read-only (a replica, or default_transaction_read_only): "
                    + "logins must be created on the primary.";
            case "42710" -> "The generated login name already exists; try again.";
            default -> "See WebAPI's log (db-credentials) for PostgreSQL's message.";
        };
        return "PostgreSQL refused to create the database login (SQLSTATE " + state + "). " + detail;
    }

    /**
     * Every CLEANUP_INTERVAL_MINUTES: drop expired logins, once per PostgreSQL
     * server. Logins belong to the server, not to a database or source: the
     * first source on a server sees the expired logins issued for every source
     * there, so the audit line names the server, not a source.
     */
    private void dropExpiredLogins() {
        try {
            Object sourceService = getSourceService();
            Iterable<?> sources = (Iterable<?>) sourceService.getClass().getMethod("getSources").invoke(sourceService);
            if (sources == null) {
                return;
            }
            Set<String> cleanedServers = new HashSet<>();
            for (Object source : sources) {
                String sourceKey = "?";
                try {
                    sourceKey = (String) source.getClass().getMethod("getSourceKey").invoke(source);
                    if (!isPostgresql(source)) {
                        continue;
                    }
                    try (Connection connection = sourceDataSource(source).getConnection()) {
                        String server = serverOf(connection.getMetaData().getURL());
                        if (!cleanedServers.add(server)) {
                            continue;
                        }
                        for (String role : issuer.dropExpired(connection, dbCredentials)) {
                            AUDIT.info("user=system action=db-credentials-drop server={} role={}", server, role);
                        }
                    }
                } catch (Exception e) {
                    LOG.debug("WebAPI Data Access: could not clean up database logins on source {}", sourceKey, e);
                }
            }
        } catch (Exception e) {
            LOG.warn("WebAPI Data Access: database login cleanup failed", e);
        }
    }

    /**
     * "host:port" of a PostgreSQL JDBC URL (jdbc:postgresql://host[:port]/db?...),
     * the unit logins belong to. Falls back to the URL without its parameters.
     */
    static String serverOf(String jdbcUrl) {
        String rest = jdbcUrl == null ? "" : jdbcUrl.replaceFirst("^jdbc:postgresql://", "");
        int end = rest.indexOf('/');
        if (end < 0) {
            end = rest.indexOf('?');
        }
        String hostPort = end < 0 ? rest : rest.substring(0, end);
        if (hostPort.isEmpty()) {
            return jdbcUrl == null ? "?" : jdbcUrl.split("\\?", 2)[0];
        }
        return hostPort.matches(".*:\\d+$") ? hostPort : hostPort + ":5432";
    }

    private static boolean isPostgresql(Object source) throws Exception {
        Object dialect = source.getClass().getMethod("getSourceDialect").invoke(source);
        return dialect != null && "postgresql".equalsIgnoreCase(dialect.toString());
    }

    // ---------------------------------------------------------------- audit and limits

    /**
     * Requests refused by @PreAuthorize never reach audited(): write their
     * audit line here, then let the refusal go on unchanged (rethrowing the
     * same exception hands it back to WebAPI's usual 403 handling).
     */
    @ExceptionHandler(AccessDeniedException.class)
    public void auditRefusal(AccessDeniedException e, HttpServletRequest request) {
        AUDIT.info("user={} action={} source={} outcome=403", currentUser(),
                auditAction((String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)),
                auditSource(request));
        throw e;
    }

    /**
     * The source key in the request's URL, or "-" for a URL without one. It
     * comes from the caller: anything that could pass for another field of the
     * audit line (spaces, =) is replaced.
     */
    static String auditSource(HttpServletRequest request) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Object sourceKey = variables instanceof Map<?, ?> map ? map.get("sourceKey") : null;
        return sourceKey == null ? "-" : sourceKey.toString().replaceAll("[^\\p{L}\\p{N}_.:-]", "?");
    }

    /** The audit action name for a request mapping, as used by audited(). */
    static String auditAction(String pattern) {
        if (pattern == null) {
            return "unknown";
        }
        if (pattern.endsWith("/{tableName}")) {
            return "table";
        }
        String[] segments = pattern.split("/");
        for (int i = segments.length - 1; i >= 0; i--) {
            if (!segments[i].isEmpty() && !segments[i].startsWith("{")) {
                return segments[i];
            }
        }
        return "unknown";
    }

    /**
     * Run work under the caller's concurrency limits and write one audit line
     * for it, whether it succeeds, fails, or is refused:
     *
     *   user=jdoe action=person-data source=CDM persons=500 tables=all format=arrow rows=81234 ms=5321 outcome=ok
     *
     * format says whether the data went out in Arrow or JSON: JSON for a client
     * that asked for Arrow means Arrow is off here (see arrowWorks).
     */
    private void audited(String action, String sourceKey, String details, AuditedWork work) throws Exception {
        String user = currentUser();
        long start = System.nanoTime();
        long rows = 0;
        String outcome = "error";
        try (Permit ignored = acquirePermit(user)) {
            rows = work.run();
            outcome = "ok";
        } catch (ResponseStatusException e) {
            outcome = Integer.toString(e.getStatusCode().value());
            throw e;
        } finally {
            AUDIT.info("user={} action={} source={} {} rows={} ms={} outcome={}",
                    user, action, sourceKey, details, rows, (System.nanoTime() - start) / 1_000_000, outcome);
        }
    }

    private Permit acquirePermit(String user) {
        Semaphore mine = userPermits.computeIfAbsent(user, u -> new Semaphore(maxConcurrentPerUser));
        if (!mine.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "At most " + maxConcurrentPerUser + " concurrent requests per user; retry later.");
        }
        if (!globalPermits.tryAcquire()) {
            mine.release();
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "WebAPI Data Access is busy; retry later.");
        }
        return () -> {
            globalPermits.release();
            mine.release();
        };
    }

    static String currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? "unknown" : auth.getName();
    }

    // ---------------------------------------------------------------- output

    @FunctionalInterface
    private interface RowsWriter {
        long write(ResultSet rs) throws SQLException, IOException;
    }

    /** Run a query and hand its result to rowsWriter; returns what rowsWriter returns. */
    private static long query(JdbcTemplate jdbc, String sql, PreparedStatementSetter params, RowsWriter rowsWriter) {
        Long rows = jdbc.query(sql, params, (ResultSetExtractor<Long>) rs -> {
            try {
                return rowsWriter.write(rs);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        return rows == null ? 0 : rows;
    }

    /** Arrow when the client accepts it and Arrow works here; JSON otherwise. */
    private boolean useArrow(HttpServletRequest request) {
        return arrowEnabled && TableResponseWriter.clientAcceptsArrow(request);
    }

    private static String formatName(boolean arrow) {
        return arrow ? "arrow" : "json";
    }

    /** Write table data in the format chosen by useArrow. See TableResponseWriter. */
    private void streamTables(HttpServletRequest request, HttpServletResponse response, boolean arrow,
                              ResponseBody body) throws Exception {
        try (TableResponseWriter writer = TableResponseWriter.open(request, response, arrow)) {
            body.write(writer);
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /** A JSON response that is not table data (the person id list). */
    private static void streamJsonOnly(HttpServletRequest request, HttpServletResponse response,
                                       JsonResponseBody body) throws Exception {
        try (JsonTableResponseWriter writer =
                     (JsonTableResponseWriter) TableResponseWriter.open(request, response, false)) {
            body.write(writer.generator());
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    @FunctionalInterface
    private interface JsonResponseBody {
        void write(JsonGenerator json) throws Exception;
    }

    /** Check once, at startup, that Arrow works; log why not otherwise. */
    private static boolean arrowWorks() {
        String reason = ArrowSupport.unavailableReason();
        if (reason == null) {
            LOG.info("WebAPI Data Access: Arrow transfer enabled.");
            return true;
        }
        LOG.warn("WebAPI Data Access: Arrow transfer disabled, answering in JSON only. Start WebAPI with the "
                + "JVM option {} to enable it, or set data-access.arrow-enabled=false to silence this. "
                + "Cause: {}", ArrowSupport.JVM_FLAG, reason);
        return false;
    }

    // ---------------------------------------------------------------- database access

    /**
     * Run work on one connection from the source's pool, inside a read-only
     * transaction: PostgreSQL refuses any write, and with autocommit off the
     * driver reads results FETCH_SIZE rows at a time instead of loading them
     * all into memory. The connection's settings are restored before it goes
     * back to the pool.
     */
    private <T> T withReadOnlyConnection(Object source, int maxRows, int timeoutSeconds, JdbcWork<T> work)
            throws Exception {

        try (Connection connection = sourceDataSource(source).getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            boolean readOnly = connection.isReadOnly();
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try {
                JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                jdbc.setFetchSize(FETCH_SIZE);
                jdbc.setMaxRows(maxRows);
                jdbc.setQueryTimeout(timeoutSeconds);
                return work.run(jdbc);
            } finally {
                try {
                    connection.rollback();
                    connection.setAutoCommit(autoCommit);
                    connection.setReadOnly(readOnly);
                } catch (SQLException ignored) {
                    // Broken connection: the pool discards it; don't hide the original error.
                }
            }
        }
    }

    private List<String> findExistingAllowedTables(
            JdbcTemplate jdbc, String schema, Set<String> allowlist) {

        if (schema == null || allowlist.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> candidates = new ArrayList<>(allowlist);
        String placeholders = String.join(
                ",", Collections.nCopies(candidates.size(), "?"));

        String sql =
                "SELECT table_name " +
                "FROM information_schema.tables " +
                "WHERE table_schema = ? " +
                "AND table_name IN (" + placeholders + ") " +
                "AND table_type IN ('BASE TABLE', 'VIEW') " +
                "ORDER BY table_name";

        List<Object> args = new ArrayList<>();
        args.add(schema);
        args.addAll(candidates);

        return jdbc.queryForList(sql, String.class, args.toArray());
    }

    private String resolveDaimonForTable(String table) {
        if (CDM_TABLES.contains(table)) return "CDM";
        if (VOCAB_TABLES.contains(table)) return "Vocabulary";
        if (RESULTS_TABLES.contains(table)) return "Results";
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Table is not in the allowed table list: " + table);
    }

    // ---------------------------------------------------------------- WebAPI access

    private Object getSourceService() throws Exception {
        return ctx.getBean(Class.forName("org.ohdsi.webapi.source.SourceService"));
    }

    private Object findSource(Object sourceService, String sourceKey) throws Exception {
        Object source = sourceService.getClass()
                .getMethod("findBySourceKey", String.class)
                .invoke(sourceService, sourceKey);

        if (source == null) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Source not found: " + sourceKey);
        }
        return source;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private String getSchemaOrNull(Object source, String daimonType) throws Exception {
        Class<?> daimonEnum = Class.forName(
                "org.ohdsi.webapi.source.SourceDaimon$DaimonType"
        );

        Method getQualifier = source.getClass()
                .getMethod("getTableQualifierOrNull", daimonEnum);

        String schema = (String) getQualifier.invoke(
                source,
                Enum.valueOf((Class<Enum>) daimonEnum, daimonType)
        );

        if (schema == null || schema.isBlank()) {
            return null;
        }

        if (!schema.matches("^[a-zA-Z0-9_]+$")) {
            throw new IllegalStateException(
                    "Invalid schema for daimon: " + daimonType);
        }

        return schema;
    }

    private String getSchema(Object source, String daimonType) throws Exception {
        String schema = getSchemaOrNull(source, daimonType);
        if (schema == null) {
            throw new IllegalStateException(
                    "Invalid or unconfigured schema for daimon: " + daimonType);
        }
        return schema;
    }

    /**
     * Same check as hasSourceAccess(#sourceKey, READ) in the @PreAuthorize
     * expressions, done through WebAPI's AuthorizationService.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private boolean hasSourceReadAccess(String sourceKey) throws Exception {
        Class<?> authorizationServiceClass = Class.forName(
                "org.ohdsi.webapi.security.authz.AuthorizationService");
        Class<?> accessTypeEnum = Class.forName(
                "org.ohdsi.webapi.security.authz.access.AccessType");

        Object authorizationService = ctx.getBean(authorizationServiceClass);
        Object read = Enum.valueOf((Class<Enum>) accessTypeEnum, "READ");

        return Boolean.TRUE.equals(authorizationServiceClass
                .getMethod("hasSourceAccess", String.class, accessTypeEnum)
                .invoke(authorizationService, sourceKey, read));
    }

    /** The connection pool WebAPI uses for this source. */
    private DataSource sourceDataSource(Object source) throws Exception {
        Class<?> sourceClass = Class.forName("org.ohdsi.webapi.source.Source");
        Class<?> daoBaseClass = Class.forName(
                "org.ohdsi.webapi.service.AbstractDaoService"
        );

        Map<String, ?> daos = ctx.getBeansOfType(daoBaseClass);
        for (Object dao : daos.values()) {
            Method getJdbc = findMethod(
                    dao.getClass(), "getSourceJdbcTemplate", sourceClass);

            if (getJdbc != null) {
                getJdbc.setAccessible(true);
                JdbcTemplate shared = (JdbcTemplate) getJdbc.invoke(dao, source);
                DataSource dataSource = shared.getDataSource();

                if (dataSource == null) {
                    throw new IllegalStateException(
                            "Resolved JdbcTemplate has no DataSource.");
                }
                return dataSource;
            }
        }

        throw new IllegalStateException(
                "Could not find getSourceJdbcTemplate(Source) on an AbstractDaoService bean.");
    }

    private Method findMethod(Class<?> clazz, String name, Class<?> paramType) {
        for (Class<?> current = clazz; current != null; current = current.getSuperclass()) {
            for (Method method : current.getDeclaredMethods()) {
                if (method.getName().equals(name)
                        && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isAssignableFrom(paramType)) {
                    return method;
                }
            }
        }
        return null;
    }
}
