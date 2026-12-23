package org.ohdsi.webapi.dataaccess;

import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.BitVector;
import org.apache.arrow.vector.DateDayVector;
import org.apache.arrow.vector.FieldVector;
import org.apache.arrow.vector.Float8Vector;
import org.apache.arrow.vector.IntVector;
import org.apache.arrow.vector.TimeStampMicroTZVector;
import org.apache.arrow.vector.TimeStampMicroVector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.ipc.ArrowStreamWriter;
import org.apache.arrow.vector.types.DateUnit;
import org.apache.arrow.vector.types.FloatingPointPrecision;
import org.apache.arrow.vector.types.TimeUnit;
import org.apache.arrow.vector.types.pojo.ArrowType;
import org.apache.arrow.vector.types.pojo.Field;
import org.apache.arrow.vector.types.pojo.FieldType;
import org.apache.arrow.vector.types.pojo.Schema;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The Arrow layout: the response is one or more Arrow IPC streams written one
 * after the other, one stream per table. Each stream's schema carries the
 * table's name in its metadata, under {@link #TABLE_KEY}. A person-data
 * response ends with a stream named "concepts" of (concept_id, concept_name),
 * when concept names were asked for and some concept ids were found.
 *
 * Column types: integers become int32 or int64; NUMERIC, REAL and DOUBLE
 * become float64 (NaN and infinity become null, as in JSON); DATE becomes
 * date32; TIMESTAMP becomes timestamp[us]; TIMESTAMPTZ becomes
 * timestamp[us, tz=UTC]; booleans stay booleans; everything else is text.
 */
final class ArrowTableResponseWriter implements TableResponseWriter {

    static final String TABLE_KEY = "data_access.table";
    static final String CONCEPTS_TABLE = "concepts";

    /** Rows per Arrow record batch: bounds the memory one table holds at a time. */
    static final int BATCH_ROWS = 10_000;

    private final OutputStream out;
    private final BufferAllocator allocator;

    ArrowTableResponseWriter(OutputStream out) {
        this.out = out;
        this.allocator = ArrowSupport.newAllocator("data-access-response");
    }

    @Override
    public long writeOnlyTable(String name, ResultSet rs) throws SQLException, IOException {
        return writeTable(name, rs, null);
    }

    @Override
    public void startTables() {
    }

    @Override
    public long writeTable(String name, ResultSet rs, Set<Long> conceptIds) throws SQLException, IOException {
        ResultSetMetaData meta = rs.getMetaData();
        int columnCount = meta.getColumnCount();
        List<Field> fields = new ArrayList<>(columnCount);
        List<Column> columns = new ArrayList<>(columnCount);
        for (int i = 1; i <= columnCount; i++) {
            String columnName = meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            Column column = Column.of(i, meta.getColumnType(i), meta.getColumnTypeName(i),
                    conceptIds != null && columnName.endsWith("_concept_id") ? conceptIds : null);
            columns.add(column);
            fields.add(new Field(columnName, FieldType.nullable(column.arrowType), null));
        }
        Schema schema = new Schema(fields, Map.of(TABLE_KEY, name));

        long rows = 0;
        try (VectorSchemaRoot root = VectorSchemaRoot.create(schema, allocator);
             ArrowStreamWriter writer = new ArrowStreamWriter(root, null, Channels.newChannel(new KeepOpen(out)))) {
            writer.start();
            root.allocateNew();
            int inBatch = 0;
            while (rs.next()) {
                for (int c = 0; c < columnCount; c++) {
                    columns.get(c).copy(rs, root.getVector(c), inBatch);
                }
                inBatch++;
                rows++;
                if (inBatch == BATCH_ROWS) {
                    root.setRowCount(inBatch);
                    writer.writeBatch();
                    root.allocateNew();
                    inBatch = 0;
                }
            }
            if (inBatch > 0) {
                root.setRowCount(inBatch);
                writer.writeBatch();
            }
            writer.end();
        }
        return rows;
    }

    @Override
    public void endTables() {
    }

    @Override
    public void writeConcepts(ResultSet rs) throws SQLException, IOException {
        writeTable(CONCEPTS_TABLE, rs, null);
    }

    @Override
    public void flush() throws IOException {
        out.flush();
    }

    @Override
    public void close() throws IOException {
        try {
            out.close();
        } finally {
            allocator.close();
        }
    }

    // ---------------------------------------------------------------- columns

    /** How one result column becomes an Arrow column. */
    private abstract static class Column {
        final int index;
        final ArrowType arrowType;

        Column(int index, ArrowType arrowType) {
            this.index = index;
            this.arrowType = arrowType;
        }

        /** Copy this column of the current row into vector at position row. */
        abstract void copy(ResultSet rs, FieldVector vector, int row) throws SQLException;

        static Column of(int index, int sqlType, String typeName, Set<Long> conceptIds) {
            return switch (sqlType) {
                case Types.BIGINT -> new Column(index, new ArrowType.Int(64, true)) {
                    @Override
                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                        long value = rs.getLong(index);
                        if (rs.wasNull()) {
                            ((BigIntVector) vector).setNull(row);
                        } else {
                            ((BigIntVector) vector).setSafe(row, value);
                            if (conceptIds != null) conceptIds.add(value);
                        }
                    }
                };
                case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> new Column(index, new ArrowType.Int(32, true)) {
                    @Override
                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                        int value = rs.getInt(index);
                        if (rs.wasNull()) {
                            ((IntVector) vector).setNull(row);
                        } else {
                            ((IntVector) vector).setSafe(row, value);
                            if (conceptIds != null) conceptIds.add((long) value);
                        }
                    }
                };
                case Types.NUMERIC, Types.DECIMAL, Types.REAL, Types.FLOAT, Types.DOUBLE ->
                        new Column(index, new ArrowType.FloatingPoint(FloatingPointPrecision.DOUBLE)) {
                            @Override
                            void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                                // Through BigDecimal for NUMERIC, so "NaN" from PostgreSQL is handled.
                                double value;
                                if (sqlType == Types.NUMERIC || sqlType == Types.DECIMAL) {
                                    BigDecimal decimal = numericOrNull(rs, index);
                                    value = decimal == null ? Double.NaN : decimal.doubleValue();
                                } else {
                                    value = rs.getDouble(index);
                                    if (rs.wasNull()) value = Double.NaN;
                                }
                                if (Double.isNaN(value) || Double.isInfinite(value)) {
                                    ((Float8Vector) vector).setNull(row);
                                } else {
                                    ((Float8Vector) vector).setSafe(row, value);
                                }
                            }
                        };
                case Types.BOOLEAN, Types.BIT -> new Column(index, ArrowType.Bool.INSTANCE) {
                    @Override
                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                        boolean value = rs.getBoolean(index);
                        if (rs.wasNull()) ((BitVector) vector).setNull(row);
                        else ((BitVector) vector).setSafe(row, value ? 1 : 0);
                    }
                };
                case Types.DATE -> new Column(index, new ArrowType.Date(DateUnit.DAY)) {
                    @Override
                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                        LocalDate value = rs.getObject(index, LocalDate.class);
                        if (value == null) ((DateDayVector) vector).setNull(row);
                        else ((DateDayVector) vector).setSafe(row, (int) value.toEpochDay());
                    }
                };
                case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE ->
                        JsonTableResponseWriter.isTimestampWithTimeZone(sqlType, typeName)
                                ? new Column(index, new ArrowType.Timestamp(TimeUnit.MICROSECOND, "UTC")) {
                                    @Override
                                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                                        OffsetDateTime value = rs.getObject(index, OffsetDateTime.class);
                                        if (value == null) ((TimeStampMicroTZVector) vector).setNull(row);
                                        else ((TimeStampMicroTZVector) vector).setSafe(row, micros(value.toInstant()));
                                    }
                                }
                                : new Column(index, new ArrowType.Timestamp(TimeUnit.MICROSECOND, null)) {
                                    @Override
                                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                                        LocalDateTime value = rs.getObject(index, LocalDateTime.class);
                                        if (value == null) ((TimeStampMicroVector) vector).setNull(row);
                                        else ((TimeStampMicroVector) vector).setSafe(
                                                row, micros(value.toInstant(ZoneOffset.UTC)));
                                    }
                                };
                default -> new Column(index, ArrowType.Utf8.INSTANCE) {
                    @Override
                    void copy(ResultSet rs, FieldVector vector, int row) throws SQLException {
                        String value = rs.getString(index);
                        if (value == null) ((VarCharVector) vector).setNull(row);
                        else ((VarCharVector) vector).setSafe(row, value.getBytes(StandardCharsets.UTF_8));
                    }
                };
            };
        }
    }

    static BigDecimal numericOrNull(ResultSet rs, int index) throws SQLException {
        try {
            return rs.getBigDecimal(index);
        } catch (SQLException e) {
            // PostgreSQL NUMERIC can hold NaN, which BigDecimal cannot.
            String text = rs.getString(index);
            if (text != null && text.equalsIgnoreCase("NaN")) {
                return null;
            }
            throw e;
        }
    }

    private static long micros(Instant instant) {
        return Math.addExact(Math.multiplyExact(instant.getEpochSecond(), 1_000_000L), instant.getNano() / 1_000);
    }

    /** Arrow closes its output when a stream ends; the next table still needs it. */
    private static final class KeepOpen extends FilterOutputStream {
        KeepOpen(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            out.flush();
        }
    }
}
