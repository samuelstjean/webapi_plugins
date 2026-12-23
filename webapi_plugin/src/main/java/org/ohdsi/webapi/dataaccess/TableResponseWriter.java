package org.ohdsi.webapi.dataaccess;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPOutputStream;

/**
 * Writes query results into an HTTP response, in JSON or in Arrow. The
 * endpoints call the same methods whatever the format; see
 * {@link JsonTableResponseWriter} and {@link ArrowTableResponseWriter} for the
 * two layouts.
 *
 * Validate everything before opening a writer: once the first bytes are sent,
 * an error can no longer change the status code, and the client sees a
 * truncated body instead.
 */
interface TableResponseWriter extends Closeable {

    String ARROW_MEDIA_TYPE = "application/vnd.apache.arrow.stream";

    /** The response is this single table (the table endpoint). Returns the rows written. */
    long writeOnlyTable(String name, ResultSet rs) throws SQLException, IOException;

    /** Before the tables of a multi-table response (person-data). */
    void startTables() throws IOException;

    /**
     * One table of a multi-table response. Returns the rows written. When
     * conceptIds is not null, the values of every *_concept_id column are
     * added to it.
     */
    long writeTable(String name, ResultSet rs, Set<Long> conceptIds) throws SQLException, IOException;

    /** After the last table of a multi-table response. */
    void endTables() throws IOException;

    /** Concept names, from a result of (concept_id, concept_name). After endTables. */
    void writeConcepts(ResultSet rs) throws SQLException, IOException;

    /** Push what has been written so far to the client. */
    void flush() throws IOException;

    /** Finish the response (closing JSON brackets, gzip trailer). */
    @Override
    void close() throws IOException;

    /** True when the client accepts Arrow (it lists the Arrow media type in Accept). */
    static boolean clientAcceptsArrow(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        return accept != null && accept.toLowerCase(Locale.ROOT).contains(ARROW_MEDIA_TYPE);
    }

    /** Open a writer of the given format on the response. */
    static TableResponseWriter open(HttpServletRequest request, HttpServletResponse response, boolean arrow)
            throws IOException {
        if (arrow) {
            response.setContentType(ARROW_MEDIA_TYPE);
            return new ArrowTableResponseWriter(openBody(request, response));
        }
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        return new JsonTableResponseWriter(openBody(request, response));
    }

    /**
     * The response's output stream, gzipped when the client accepts it. With
     * syncFlush, flush() pushes the data compressed so far to the client.
     */
    static OutputStream openBody(HttpServletRequest request, HttpServletResponse response) throws IOException {
        OutputStream out = response.getOutputStream();
        String acceptEncoding = request.getHeader("Accept-Encoding");
        if (acceptEncoding != null && acceptEncoding.toLowerCase(Locale.ROOT).contains("gzip")) {
            response.setHeader("Content-Encoding", "gzip");
            response.addHeader("Vary", "Accept-Encoding");
            out = new GZIPOutputStream(out, 64 * 1024, true);
        }
        response.addHeader("Vary", "Accept");
        return out;
    }
}
