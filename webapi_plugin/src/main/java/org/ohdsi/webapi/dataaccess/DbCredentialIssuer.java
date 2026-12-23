package org.ohdsi.webapi.dataaccess;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Issues short-lived PostgreSQL logins for DatabaseConnector (POST
 * /data-access/{sourceKey}/db-credentials) and drops them once expired.
 *
 * A login is a role named wda_<user>_<random>, member of a NOLOGIN group role
 * that holds the actual grants. Its session role defaults to that group role,
 * so the tables it creates belong to the group and survive when the login is
 * dropped. VALID UNTIL only stops new logins: running sessions go on.
 *
 * The password never reaches the database server in clear text: the role is
 * created with a SCRAM-SHA-256 verifier computed here, so statement logging
 * on the server cannot record it. It is returned once, to the caller, and not
 * kept anywhere.
 */
final class DbCredentialIssuer {

    static final String ROLE_PREFIX = "wda_";
    private static final Pattern ROLE_NAME = Pattern.compile("^[a-z_][a-z0-9_]{0,62}$");
    private static final Pattern JDBC_URL = Pattern.compile(
            "^jdbc:postgresql://(\\[[^]]+]|[^/:?,\\[]+)(?::(\\d+))?(?:/([^?]*))?.*$");
    private static final int USER_PART_MAX = 40;
    private static final int RANDOM_PART_LENGTH = 8;
    private static final int PASSWORD_BYTES = 32;
    private static final int SCRAM_ITERATIONS = 4096;
    private static final char[] ALPHANUMERIC = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    /** Settings from data-access.db-credentials.* */
    record Settings(boolean enabled, int ttlMinutes, String groupRole, int connectionLimit,
                    String publicHost, Integer publicPort, String sslmode) {
        Settings {
            if (ttlMinutes < 1) {
                throw new IllegalArgumentException("data-access.db-credentials.ttl-minutes must be at least 1");
            }
            if (connectionLimit < 1) {
                throw new IllegalArgumentException(
                        "data-access.db-credentials.connection-limit must be at least 1");
            }
            if (!ROLE_NAME.matcher(groupRole).matches()) {
                throw new IllegalArgumentException(
                        "data-access.db-credentials.group-role must be a plain lower-case role name: " + groupRole);
            }
            if (!Set.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full").contains(sslmode)) {
                throw new IllegalArgumentException("data-access.db-credentials.sslmode is not a PostgreSQL sslmode: "
                        + sslmode);
            }
        }
    }

    /** A login just created. The password exists only in this object and the HTTP response. */
    record Login(String role, String password, Instant expiresAt) {
        @Override
        public String toString() {
            return "Login[role=" + role + ", expiresAt=" + expiresAt + "]";
        }
    }

    /** Where clients reach the database. */
    record Endpoint(String host, int port, String database) {
    }

    private final SecureRandom random;

    DbCredentialIssuer(SecureRandom random) {
        this.random = random;
    }

    /** wda_<user, lower-cased, other characters as _, at most 40>_<8 random letters/digits>. */
    String roleName(String user) {
        String cleaned = (user == null ? "" : user).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (cleaned.length() > USER_PART_MAX) {
            cleaned = cleaned.substring(0, USER_PART_MAX);
        }
        if (cleaned.isEmpty()) {
            cleaned = "user";
        }
        StringBuilder name = new StringBuilder(ROLE_PREFIX).append(cleaned).append('_');
        for (int i = 0; i < RANDOM_PART_LENGTH; i++) {
            name.append(ALPHANUMERIC[random.nextInt(ALPHANUMERIC.length)]);
        }
        return name.toString();
    }

    /** 32 random bytes, base64url without padding (43 characters, all ASCII). */
    String newPassword() {
        byte[] bytes = new byte[PASSWORD_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * The SCRAM-SHA-256 verifier PostgreSQL stores for this password (RFC 5802 /
     * RFC 7677), in the form CREATE ROLE ... PASSWORD accepts as already
     * encrypted. The password must be ASCII, so SASLprep leaves it unchanged.
     */
    String scramVerifier(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        return scramVerifier(password, salt, SCRAM_ITERATIONS);
    }

    static String scramVerifier(String password, byte[] salt, int iterations) {
        try {
            SecretKeyFactory pbkdf2 = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            byte[] salted = pbkdf2.generateSecret(
                    new PBEKeySpec(password.toCharArray(), salt, iterations, 256)).getEncoded();
            byte[] clientKey = hmac(salted, "Client Key");
            byte[] storedKey = MessageDigest.getInstance("SHA-256").digest(clientKey);
            byte[] serverKey = hmac(salted, "Server Key");
            Base64.Encoder b64 = Base64.getEncoder();
            return "SCRAM-SHA-256$" + iterations + ":" + b64.encodeToString(salt)
                    + "$" + b64.encodeToString(storedKey) + ":" + b64.encodeToString(serverKey);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SCRAM-SHA-256 is not available in this JVM", e);
        }
    }

    private static byte[] hmac(byte[] key, String message) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(message.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Create the login on this connection, in one transaction. Statements are
     * built by the server's format() (%I and %L quoting), never by string
     * concatenation here.
     */
    Login issue(Connection connection, Settings settings, String user) throws SQLException {
        String role = roleName(user);
        String password = newPassword();
        Instant expiresAt = Instant.now().plus(settings.ttlMinutes(), ChronoUnit.MINUTES)
                .truncatedTo(ChronoUnit.SECONDS);

        boolean autoCommit = connection.getAutoCommit();
        boolean readOnly = connection.isReadOnly();
        connection.setReadOnly(false);
        connection.setAutoCommit(false);
        try {
            execute(connection,
                    "SELECT format('CREATE ROLE %I LOGIN PASSWORD %L VALID UNTIL %L CONNECTION LIMIT %s IN ROLE %I', "
                            + "?::text, ?::text, ?::text, ?::int, ?::text)",
                    role, scramVerifier(password), expiresAt.toString(), settings.connectionLimit(),
                    settings.groupRole());
            execute(connection, "SELECT format('ALTER ROLE %I SET role = %L', ?::text, ?::text)",
                    role, settings.groupRole());
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
            connection.setReadOnly(readOnly);
        }
        return new Login(role, password, expiresAt);
    }

    /**
     * Drop the expired logins of this group role that have no session left.
     * Returns the roles dropped. A role that cannot be dropped (it still owns
     * something) is skipped and reported in the list as "name (kept: reason)".
     */
    List<String> dropExpired(Connection connection, Settings settings) throws SQLException {
        List<String> candidates = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT r.rolname FROM pg_roles r"
                        + " JOIN pg_auth_members m ON m.member = r.oid"
                        + " JOIN pg_roles g ON g.oid = m.roleid AND g.rolname = ?"
                        + " WHERE r.rolname LIKE 'wda\\_%' AND r.rolcanlogin"
                        + " AND r.rolvaliduntil IS NOT NULL AND r.rolvaliduntil < now()"
                        + " AND NOT EXISTS (SELECT 1 FROM pg_stat_activity a WHERE a.usename = r.rolname)")) {
            ps.setString(1, settings.groupRole());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    candidates.add(rs.getString(1));
                }
            }
        }
        List<String> done = new ArrayList<>();
        boolean autoCommit = connection.getAutoCommit();
        boolean readOnly = connection.isReadOnly();
        connection.setReadOnly(false);
        connection.setAutoCommit(true);
        try {
            for (String role : candidates) {
                try {
                    execute(connection, "SELECT format('DROP ROLE IF EXISTS %I', ?::text)", role);
                    done.add(role);
                } catch (SQLException e) {
                    done.add(role + " (kept: " + e.getMessage() + ")");
                }
            }
        } finally {
            connection.setAutoCommit(autoCommit);
            connection.setReadOnly(readOnly);
        }
        return done;
    }

    /** Host, port and database clients should use: the public ones if set, else WebAPI's own. */
    static Endpoint endpoint(String jdbcUrl, String currentDatabase, Settings settings) {
        String host = null;
        int port = 5432;
        String database = currentDatabase;
        Matcher m = JDBC_URL.matcher(jdbcUrl == null ? "" : jdbcUrl);
        if (m.matches()) {
            host = m.group(1);
            if (m.group(2) != null) {
                port = Integer.parseInt(m.group(2));
            }
            if ((database == null || database.isBlank()) && m.group(3) != null && !m.group(3).isBlank()) {
                database = m.group(3);
            }
        }
        if (settings.publicHost() != null && !settings.publicHost().isBlank()) {
            host = settings.publicHost();
        }
        if (settings.publicPort() != null) {
            port = settings.publicPort();
        }
        if (host == null) {
            throw new IllegalStateException("Cannot tell the database host from WebAPI's JDBC URL; set "
                    + "data-access.db-credentials.public-host");
        }
        return new Endpoint(host, port, database);
    }

    /** Run "SELECT format(...)" with these parameters, then execute the statement it returns. */
    private static void execute(Connection connection, String formatQuery, Object... params) throws SQLException {
        String statement;
        try (PreparedStatement ps = connection.prepareStatement(formatQuery)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                statement = rs.getString(1);
            }
        }
        try (Statement st = connection.createStatement()) {
            st.execute(statement);
        }
    }
}
