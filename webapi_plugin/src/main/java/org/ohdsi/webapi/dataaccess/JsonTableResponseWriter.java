package org.ohdsi.webapi.dataaccess;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.Set;

/**
 * The JSON layout. A table is {"columns": [...], "rows": [[...], ...]}, with
 * dates as ISO-8601 strings. A multi-table response is
 *
 *   {"tables": {"person": {table}, ...}, "concepts": {"8507": "MALE", ...}}
 *
 * The JSON is written by hand rather than by WebAPI's ObjectMapper, which is
 * configured to write dates as numbers.
 */
final class JsonTableResponseWriter implements TableResponseWriter {

    private static final JsonFactory JSON = new JsonFactory();

    private final JsonGenerator json;
    private boolean multiTable;

    JsonTableResponseWriter(OutputStream out) throws IOException {
        this.json = JSON.createGenerator(out);
    }

    /** For other JSON responses (the person id list). */
    JsonGenerator generator() {
        return json;
    }

    @Override
    public long writeOnlyTable(String name, ResultSet rs) throws SQLException, IOException {
        return writeTableBody(rs, null);
    }

    @Override
    public void startTables() throws IOException {
        multiTable = true;
        json.writeStartObject();
        json.writeObjectFieldStart("tables");
    }

    @Override
    public long writeTable(String name, ResultSet rs, Set<Long> conceptIds) throws SQLException, IOException {
        json.writeFieldName(name);
        return writeTableBody(rs, conceptIds);
    }

    @Override
    public void endTables() throws IOException {
        json.writeEndObject();
    }

    @Override
    public void writeConcepts(ResultSet rs) throws SQLException, IOException {
        json.writeObjectFieldStart("concepts");
        while (rs.next()) {
            json.writeStringField(Long.toString(rs.getLong(1)), rs.getString(2));
        }
        json.writeEndObject();
    }

    @Override
    public void flush() throws IOException {
        json.flush();
    }

    /** Closing the generator closes the stream, which finishes the gzip trailer. */
    @Override
    public void close() throws IOException {
        if (multiTable) {
            json.writeEndObject();
        }
        json.close();
    }

    private long writeTableBody(ResultSet rs, Set<Long> conceptIds) throws SQLException, IOException {
        ResultSetMetaData meta = rs.getMetaData();
        int columnCount = meta.getColumnCount();
        int[] types = new int[columnCount + 1];
        String[] typeNames = new String[columnCount + 1];
        boolean[] isConceptId = new boolean[columnCount + 1];

        json.writeStartObject();
        json.writeArrayFieldStart("columns");
        for (int i = 1; i <= columnCount; i++) {
            String name = meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            types[i] = meta.getColumnType(i);
            typeNames[i] = meta.getColumnTypeName(i);
            isConceptId[i] = conceptIds != null && name.endsWith("_concept_id");
            json.writeString(name);
        }
        json.writeEndArray();

        long rows = 0;
        json.writeArrayFieldStart("rows");
        while (rs.next()) {
            json.writeStartArray();
            for (int i = 1; i <= columnCount; i++) {
                writeValue(rs, i, types[i], typeNames[i]);
                if (isConceptId[i]) {
                    long id = rs.getLong(i);
                    if (!rs.wasNull()) {
                        conceptIds.add(id);
                    }
                }
            }
            json.writeEndArray();
            rows++;
        }
        json.writeEndArray();
        json.writeEndObject();
        return rows;
    }

    private void writeValue(ResultSet rs, int i, int type, String typeName) throws SQLException, IOException {
        switch (type) {
            case Types.BIGINT, Types.INTEGER, Types.SMALLINT, Types.TINYINT -> {
                long value = rs.getLong(i);
                if (rs.wasNull()) json.writeNull(); else json.writeNumber(value);
            }
            case Types.NUMERIC, Types.DECIMAL -> {
                BigDecimal value = ArrowTableResponseWriter.numericOrNull(rs, i);
                if (value == null) json.writeNull(); else json.writeNumber(value);
            }
            case Types.REAL, Types.FLOAT, Types.DOUBLE -> {
                double value = rs.getDouble(i);
                if (rs.wasNull() || Double.isNaN(value) || Double.isInfinite(value)) json.writeNull();
                else json.writeNumber(value);
            }
            case Types.BOOLEAN, Types.BIT -> {
                boolean value = rs.getBoolean(i);
                if (rs.wasNull()) json.writeNull(); else json.writeBoolean(value);
            }
            case Types.DATE -> {
                LocalDate value = rs.getObject(i, LocalDate.class);
                if (value == null) json.writeNull(); else json.writeString(value.toString());
            }
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> {
                // PgJDBC reports timestamptz as TIMESTAMP; it only converts to OffsetDateTime.
                Object value = isTimestampWithTimeZone(type, typeName)
                        ? rs.getObject(i, OffsetDateTime.class)
                        : rs.getObject(i, LocalDateTime.class);
                if (value == null) json.writeNull(); else json.writeString(value.toString());
            }
            default -> {
                String value = rs.getString(i);
                if (value == null) json.writeNull(); else json.writeString(value);
            }
        }
    }

    static boolean isTimestampWithTimeZone(int type, String typeName) {
        return type == Types.TIMESTAMP_WITH_TIMEZONE || "timestamptz".equalsIgnoreCase(typeName);
    }
}
