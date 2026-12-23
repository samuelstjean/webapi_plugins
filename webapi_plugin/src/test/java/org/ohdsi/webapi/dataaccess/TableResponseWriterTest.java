package org.ohdsi.webapi.dataaccess;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.ipc.ArrowStreamReader;
import org.apache.arrow.vector.types.pojo.Schema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Both response formats, on an in-memory H2 database holding every column type
 * the writers handle. Run by Maven with the JVM flag Arrow needs.
 */
class TableResponseWriterTest {

    private static Connection db;

    @BeforeAll
    static void createDatabase() throws Exception {
        db = DriverManager.getConnection("jdbc:h2:mem:test;MODE=PostgreSQL");
        try (Statement st = db.createStatement()) {
            st.execute("""
                    CREATE TABLE measurement (
                        measurement_id BIGINT, person_id INTEGER, measurement_concept_id INTEGER,
                        measurement_date DATE, measurement_datetime TIMESTAMP,
                        recorded_at TIMESTAMP WITH TIME ZONE,
                        value_as_number NUMERIC(10, 2), ratio DOUBLE PRECISION, verified BOOLEAN,
                        measurement_source_value VARCHAR(50))""");
            st.execute("""
                    INSERT INTO measurement VALUES
                      (1, 101, 3004249, DATE '2019-02-04', TIMESTAMP '2019-02-04 13:45:30.123456',
                       TIMESTAMP WITH TIME ZONE '2019-02-04 13:45:00+02:00', 142.50, 0.5, TRUE, 'SBP'),
                      (2, 102, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)""");
            st.execute("CREATE TABLE concept (concept_id BIGINT, concept_name VARCHAR(255))");
            st.execute("INSERT INTO concept VALUES (3004249, 'Systolic blood pressure')");
        }
    }

    @AfterAll
    static void closeDatabase() throws Exception {
        db.close();
    }

    private static ResultSet query(String sql) throws Exception {
        return db.createStatement().executeQuery(sql);
    }

    /** A person-data response: measurement, then concept names. */
    private static byte[] personData(TableResponseWriterFactory factory, Set<Long> conceptIds) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TableResponseWriter writer = factory.open(out)) {
            writer.startTables();
            assertEquals(2, writer.writeTable("measurement", query("SELECT * FROM measurement ORDER BY 1"), conceptIds));
            writer.endTables();
            writer.writeConcepts(query("SELECT concept_id, concept_name FROM concept"));
        }
        return out.toByteArray();
    }

    @FunctionalInterface
    private interface TableResponseWriterFactory {
        TableResponseWriter open(ByteArrayOutputStream out) throws Exception;
    }

    // ---------------------------------------------------------------- JSON

    @Test
    void jsonPersonData() throws Exception {
        Set<Long> conceptIds = new HashSet<>();
        JsonNode root = new ObjectMapper().readTree(personData(JsonTableResponseWriter::new, conceptIds));

        assertEquals(Set.of(3004249L), conceptIds);
        JsonNode table = root.get("tables").get("measurement");
        assertEquals("measurement_id", table.get("columns").get(0).asText());
        JsonNode row = table.get("rows").get(0);
        assertEquals("2019-02-04", row.get(3).asText());
        assertEquals("2019-02-04T13:45:30.123456", row.get(4).asText());
        assertEquals(142.50, row.get(6).asDouble());
        assertTrue(row.get(8).asBoolean());
        assertTrue(table.get("rows").get(1).get(2).isNull());
        assertEquals("Systolic blood pressure", root.get("concepts").get("3004249").asText());
    }

    // ---------------------------------------------------------------- Arrow

    @Test
    void arrowIsAvailableWithTheJvmFlag() {
        assertNull(ArrowSupport.unavailableReason());
    }

    @Test
    void arrowPersonDataIsOneStreamPerTable() throws Exception {
        Set<Long> conceptIds = new HashSet<>();
        byte[] body = personData(out -> new ArrowTableResponseWriter(out), conceptIds);
        assertEquals(Set.of(3004249L), conceptIds);

        // Also left in target/ for the Python client tests to read, if run afterwards.
        Path fixture = Path.of("target", "arrow-person-data.bin");
        Files.createDirectories(fixture.getParent());
        Files.write(fixture, body);

        Map<String, List<Map<String, Object>>> tables = readArrowStreams(body);
        assertEquals(List.of("measurement", "concepts"), new ArrayList<>(tables.keySet()));

        Map<String, Object> first = tables.get("measurement").get(0);
        assertEquals(1L, first.get("measurement_id"));
        assertEquals(101, first.get("person_id"));
        assertEquals((int) LocalDate.of(2019, 2, 4).toEpochDay(), first.get("measurement_date"));
        assertEquals(LocalDateTime.of(2019, 2, 4, 13, 45, 30, 123_456_000), first.get("measurement_datetime"));
        // 13:45+02:00 is 11:45 UTC, stored as microseconds since the epoch
        assertEquals(1549280700L * 1_000_000L, first.get("recorded_at"));
        assertEquals(142.5, first.get("value_as_number"));
        assertEquals(true, first.get("verified"));
        assertEquals("SBP", first.get("measurement_source_value").toString());

        Map<String, Object> second = tables.get("measurement").get(1);
        assertNull(second.get("measurement_concept_id"));
        assertNull(second.get("value_as_number"));

        Map<String, Object> concept = tables.get("concepts").get(0);
        assertEquals(3004249L, concept.get("concept_id"));
        assertEquals("Systolic blood pressure", concept.get("concept_name").toString());
    }

    @Test
    void arrowSplitsLargeTablesIntoBatches() throws Exception {
        try (Statement st = db.createStatement()) {
            st.execute("CREATE TABLE big AS SELECT X AS id FROM SYSTEM_RANGE(1, 25000)");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TableResponseWriter writer = new ArrowTableResponseWriter(out)) {
            assertEquals(25_000, writer.writeOnlyTable("big", query("SELECT id FROM big ORDER BY id")));
        }
        List<Map<String, Object>> rows = readArrowStreams(out.toByteArray()).get("big");
        assertEquals(25_000, rows.size());
        assertEquals(25_000L, rows.get(24_999).get("id"));
    }

    @Test
    void arrowEmptyTableStillHasItsColumns() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (TableResponseWriter writer = new ArrowTableResponseWriter(out)) {
            writer.writeOnlyTable("measurement", query("SELECT * FROM measurement WHERE 1 = 0"));
        }
        try (RootAllocator allocator = new RootAllocator();
             ArrowStreamReader reader = new ArrowStreamReader(new ByteArrayInputStream(out.toByteArray()), allocator)) {
            Schema schema = reader.getVectorSchemaRoot().getSchema();
            assertEquals(10, schema.getFields().size());
            assertEquals("measurement", schema.getCustomMetadata().get(ArrowTableResponseWriter.TABLE_KEY));
        }
    }

    /** Read concatenated Arrow streams: table name -> rows as column -> value. */
    private static Map<String, List<Map<String, Object>>> readArrowStreams(byte[] body) throws Exception {
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        InputStream in = new ByteArrayInputStream(body);
        InputStream keepOpen = new FilterInputStream(in) {
            @Override
            public void close() {
            }
        };
        try (RootAllocator allocator = new RootAllocator()) {
            while (in.available() > 0) {
                try (ArrowStreamReader reader = new ArrowStreamReader(keepOpen, allocator)) {
                    VectorSchemaRoot root = reader.getVectorSchemaRoot();
                    String name = root.getSchema().getCustomMetadata().get(ArrowTableResponseWriter.TABLE_KEY);
                    List<Map<String, Object>> rows = tables.computeIfAbsent(name, n -> new ArrayList<>());
                    while (reader.loadNextBatch()) {
                        for (int r = 0; r < root.getRowCount(); r++) {
                            Map<String, Object> row = new LinkedHashMap<>();
                            for (var vector : root.getFieldVectors()) {
                                row.put(vector.getName(), vector.isNull(r) ? null : rawValue(vector, r));
                            }
                            rows.add(row);
                        }
                    }
                }
            }
        }
        return tables;
    }

    /** Dates and UTC timestamps as their stored numbers, to check them exactly. */
    private static Object rawValue(org.apache.arrow.vector.FieldVector vector, int row) {
        if (vector instanceof org.apache.arrow.vector.DateDayVector dates) {
            return dates.get(row);
        }
        if (vector instanceof org.apache.arrow.vector.TimeStampMicroTZVector stamps) {
            return stamps.get(row);
        }
        return vector.getObject(row);
    }
}
