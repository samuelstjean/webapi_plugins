package org.ohdsi.webapi.dataaccess;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.server.ResponseStatusException;

import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The parts of the database-login feature that need no database. */
class DbCredentialIssuerTest {

    private static final DbCredentialIssuer.Settings DEFAULTS =
            new DbCredentialIssuer.Settings(true, 60, "cdm_maintenance", 16, "", null, "verify-full");

    private final DbCredentialIssuer issuer = new DbCredentialIssuer(new SecureRandom());

    @Test
    void roleNamesAreSafeIdentifiers() {
        String name = issuer.roleName("J.Doe@Example.org");
        assertTrue(name.matches("^wda_j_doe_example_org_[a-z0-9]{8}$"), name);

        String quote = issuer.roleName("x\"; DROP ROLE postgres; --");
        assertTrue(quote.matches("^wda_[a-z0-9_]+$"), quote);

        String longName = issuer.roleName("a".repeat(200));
        assertEquals("wda_".length() + 40 + 1 + 8, longName.length());
        assertTrue(longName.length() <= 63, "PostgreSQL identifiers are at most 63 bytes");

        assertTrue(issuer.roleName("").matches("^wda_user_[a-z0-9]{8}$"));
        assertTrue(issuer.roleName(null).matches("^wda_user_[a-z0-9]{8}$"));
        assertFalse(issuer.roleName("jdoe").equals(issuer.roleName("jdoe")), "random part differs");
    }

    @Test
    void passwordsAreLongRandomAndAscii() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            String password = issuer.newPassword();
            assertEquals(43, password.length());
            assertTrue(password.matches("^[A-Za-z0-9_-]+$"), password);
            seen.add(password);
        }
        assertEquals(100, seen.size());
    }

    @Test
    void scramVerifierMatchesAnIndependentImplementation() {
        byte[] salt = new byte[16];
        for (int i = 0; i < salt.length; i++) {
            salt[i] = (byte) i;
        }
        // Computed with Python's hashlib.pbkdf2_hmac / hmac / sha256.
        assertEquals("SCRAM-SHA-256$4096:AAECAwQFBgcICQoLDA0ODw=="
                        + "$zHCdol2044/ZyWzPLi7oxApCkamKw9Z+E4U/QApd/5Y=:dd5peBOitVnLNFu7VmwP+HiDaaw4OUCv396eVCWhYiE=",
                DbCredentialIssuer.scramVerifier("pencil", salt, 4096));

        String verifier = issuer.scramVerifier("secret");
        assertTrue(verifier.startsWith("SCRAM-SHA-256$4096:"));
        assertFalse(verifier.contains("secret"));
    }

    @Test
    void loginNeverPrintsItsPassword() {
        DbCredentialIssuer.Login login = new DbCredentialIssuer.Login("wda_x", "topsecret", java.time.Instant.EPOCH);
        assertFalse(login.toString().contains("topsecret"));
    }

    @Test
    void settingsRejectUnsafeValues() {
        assertThrows(IllegalArgumentException.class,
                () -> new DbCredentialIssuer.Settings(true, 60, "Cdm Maintenance", 16, "", null, "verify-full"));
        assertThrows(IllegalArgumentException.class,
                () -> new DbCredentialIssuer.Settings(true, 60, "x; drop", 16, "", null, "verify-full"));
        assertThrows(IllegalArgumentException.class,
                () -> new DbCredentialIssuer.Settings(true, 0, "cdm_maintenance", 16, "", null, "verify-full"));
        assertThrows(IllegalArgumentException.class,
                () -> new DbCredentialIssuer.Settings(true, 60, "cdm_maintenance", 0, "", null, "verify-full"));
        assertThrows(IllegalArgumentException.class,
                () -> new DbCredentialIssuer.Settings(true, 60, "cdm_maintenance", 16, "", null, "maybe"));
    }

    @Test
    void endpointComesFromTheJdbcUrlUnlessOverridden() {
        assertEquals(new DbCredentialIssuer.Endpoint("db.internal", 5433, "synthea10"),
                DbCredentialIssuer.endpoint("jdbc:postgresql://db.internal:5433/synthea10?ssl=true", "synthea10",
                        DEFAULTS));
        assertEquals(new DbCredentialIssuer.Endpoint("db.internal", 5432, "cdm"),
                DbCredentialIssuer.endpoint("jdbc:postgresql://db.internal/cdm", null, DEFAULTS));
        assertEquals(new DbCredentialIssuer.Endpoint("[::1]", 5432, "cdm"),
                DbCredentialIssuer.endpoint("jdbc:postgresql://[::1]/cdm", "cdm", DEFAULTS));

        DbCredentialIssuer.Settings overridden =
                new DbCredentialIssuer.Settings(true, 60, "cdm_maintenance", 16, "db.example.org", 6432, "require");
        assertEquals(new DbCredentialIssuer.Endpoint("db.example.org", 6432, "synthea10"),
                DbCredentialIssuer.endpoint("jdbc:postgresql://10.0.0.5:5432/synthea10", "synthea10", overridden));

        assertThrows(IllegalStateException.class,
                () -> DbCredentialIssuer.endpoint("jdbc:somethingelse:x", "cdm", DEFAULTS));
    }

    @Test
    void auditActionsMatchTheNamesAuditedUses() {
        assertEquals("sources", DataAccessPlugin.auditAction("/data-access/sources"));
        assertEquals("tables", DataAccessPlugin.auditAction("/data-access/{sourceKey}/tables"));
        assertEquals("table", DataAccessPlugin.auditAction("/data-access/{sourceKey}/tables/{tableName}"));
        assertEquals("person-data", DataAccessPlugin.auditAction("/data-access/{sourceKey}/person-data"));
        assertEquals("db-credentials", DataAccessPlugin.auditAction("/data-access/{sourceKey}/db-credentials"));
        assertEquals("unknown", DataAccessPlugin.auditAction(null));
    }

    /**
     * Database logins need DB_MAINTENANCE and source READ, never DATA_ACCESS;
     * the data endpoints keep DATA_ACCESS. Neither permission opens the other.
     */
    @Test
    void dbCredentialsNeedDbMaintenanceNotDataAccess() {
        assertEquals("isPermitted('DATA_ACCESS') and hasSourceAccess(#sourceKey, READ)",
                preAuthorizeOf("/{sourceKey}/person-data"));
        String dbCredentials = preAuthorizeOf("/{sourceKey}/db-credentials");
        assertEquals("isPermitted('DB_MAINTENANCE') and hasSourceAccess(#sourceKey, READ)", dbCredentials);
        assertFalse(dbCredentials.contains("DATA_ACCESS"));
    }

    /**
     * Listing sources is open to both permissions, so a nightly maintenance
     * account can find its sources; it carries no data.
     */
    @Test
    void sourcesListedForDataAccessOrDbMaintenance() throws Exception {
        PreAuthorize rule = DataAccessPlugin.class.getMethod("listAuthorizedSources")
                .getAnnotation(PreAuthorize.class);
        assertEquals("isPermitted('DATA_ACCESS') or isPermitted('DB_MAINTENANCE')", rule.value());
    }

    @Test
    void loginFailuresSayWhatToFix() {
        assertTrue(DataAccessPlugin.loginFailureHint("42501", "cdm_maintenance")
                .contains("CREATEROLE and ADMIN OPTION on cdm_maintenance"));
        assertTrue(DataAccessPlugin.loginFailureHint("42704", "cdm_maintenance")
                .contains("cdm_maintenance does not exist"));
        assertTrue(DataAccessPlugin.loginFailureHint("25006", "g").contains("read-only"));
        assertTrue(DataAccessPlugin.loginFailureHint(null, "g").contains("SQLSTATE unknown"));
    }

    @Test
    void turnedOffAnswers404() {
        DataAccessPlugin plugin = new DataAccessPlugin(null, 4, 32, false,
                false, 60, "cdm_maintenance", 16, "", null, "verify-full");
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> plugin.issueDbCredentials("SRC", null));
        assertEquals(HttpStatus.NOT_FOUND, e.getStatusCode());
        plugin.destroy();
    }

    private static String preAuthorizeOf(String path) {
        Method method = Arrays.stream(DataAccessPlugin.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(PostMapping.class))
                .filter(m -> Arrays.asList(m.getAnnotation(PostMapping.class).value()).contains(path))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No @PostMapping " + path));
        PreAuthorize rule = method.getAnnotation(PreAuthorize.class);
        assertNotNull(rule, path + " has no @PreAuthorize");
        return rule.value();
    }

    @Test
    void cleanupNamesTheServerOfASourceUrl() {
        assertEquals("db:5432", DataAccessPlugin.serverOf("jdbc:postgresql://db:5432/omop?sslmode=verify-full"));
        assertEquals("db:5432", DataAccessPlugin.serverOf("jdbc:postgresql://db/omop"));
        assertEquals("127.0.0.1:55440", DataAccessPlugin.serverOf("jdbc:postgresql://127.0.0.1:55440/ohdsi"));
        assertEquals("db:5433", DataAccessPlugin.serverOf("jdbc:postgresql://db:5433?ssl=true"));
    }
}
