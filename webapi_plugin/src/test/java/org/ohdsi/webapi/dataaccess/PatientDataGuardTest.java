package org.ohdsi.webapi.dataaccess;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.ohdsi.webapi.cohortdefinition.CohortSampleService;
import org.ohdsi.webapi.person.PersonService;
import org.ohdsi.webapi.security.authz.AuthorizationService;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** The guard in a small Spring MVC application, with stand-ins for WebAPI's classes. */
class PatientDataGuardTest {

    private static final String EN = "Access to individual patient data is restricted.";
    private static final String FR = "L'accès aux données individuelles des patients est restreint.";

    /** As WebAPI sets it up: trailing slashes accepted, refusals answered as {"message": ...}. */
    @Configuration
    @EnableWebMvc
    static class Web implements WebMvcConfigurer {
        @Override
        @SuppressWarnings("deprecation")
        public void configurePathMatch(PathMatchConfigurer configurer) {
            configurer.setUseTrailingSlashMatch(true);
        }
    }

    @RestControllerAdvice
    static class Errors {
        @ExceptionHandler(AccessDeniedException.class)
        ResponseEntity<Map<String, String>> denied(AccessDeniedException e) {
            return ResponseEntity.status(403).body(Map.of("message", e.getMessage()));
        }
    }

    @RestController
    static class Reports {
        @GetMapping("/cdmresults/{sourceKey}/person")
        String person() {
            return "report";
        }
    }

    /** A patient profile endpoint the guard does not know. */
    @RestController
    static class MovedPersonService {
        @GetMapping("/{source}/person/{id}")
        String profile() {
            return "profile";
        }
    }

    private final ListAppender<ILoggingEvent> audit = new ListAppender<>();
    private AnnotationConfigWebApplicationContext ctx;
    private AuthorizationService authorization;
    private MockMvc mvc;

    @BeforeEach
    void start() {
        ctx = application(PersonService.class, CohortSampleService.class);
        authorization = ctx.getBean(AuthorizationService.class);
        mvc = MockMvcBuilders.webAppContextSetup(ctx).build();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("jdoe", ""));
        audit.start();
        auditLogger().addAppender(audit);
    }

    @AfterEach
    void stop() {
        auditLogger().detachAppender(audit);
        SecurityContextHolder.clearContext();
        ctx.close();
    }

    private static Logger auditLogger() {
        return (Logger) DataAccessPlugin.AUDIT;
    }

    private static AnnotationConfigWebApplicationContext application(Class<?>... controllers) {
        AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()); // as WebAPI does
        context.register(Web.class, Errors.class, Reports.class, AuthorizationService.class, PatientDataGuard.class);
        context.register(controllers);
        context.refresh();
        return context;
    }

    private int statusOf(RequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private int calls() {
        return ctx.getBean(PersonService.class).calls + ctx.getBean(CohortSampleService.class).calls;
    }

    private String auditLine() {
        assertEquals(1, audit.list.size(), "one audit line per request");
        return audit.list.get(0).getFormattedMessage();
    }

    @ParameterizedTest
    @CsvSource({
            "GET,    /CDM/person/12",
            "GET,    /CDM/person/12/",
            "HEAD,   /CDM/person/12",
            "GET,    /CDM/person/12?cohort=3",
            "GET,    /cohortsample/3/CDM",
            "GET,    /cohortsample/3/CDM/",
            "GET,    /cohortsample/3/CDM/5",
            "HEAD,   /cohortsample/3/CDM/5",
            "GET,    /cohortsample/has-samples/3",
            "GET,    /cohortsample/has-samples/3/CDM",
            "POST,   /cohortsample/3/CDM",
            "POST,   /cohortsample/3/CDM/5/refresh",
            "DELETE, /cohortsample/3/CDM",
            "DELETE, /cohortsample/3/CDM/5",
    })
    void patientDataNeedsThePermission(String method, String url) throws Exception {
        authorization.permissions.add("read:source");
        assertEquals(403, statusOf(request(HttpMethod.valueOf(method), url)));
        assertEquals(0, calls(), "WebAPI's method must not run");

        authorization.permissions.add("DATA_ACCESS");
        assertEquals(200, statusOf(request(HttpMethod.valueOf(method), url)));
        assertEquals(1, calls());
    }

    @Test
    void administratorsPass() throws Exception {
        authorization.permissions.add("*");
        assertEquals(200, statusOf(get("/CDM/person/12")));
    }

    @Test
    void aggregateReportsAreNotAffected() throws Exception {
        assertEquals(200, statusOf(get("/cdmresults/CDM/person")));
        assertTrue(audit.list.isEmpty());
    }

    @Test
    void aFailingPermissionCheckRefusesAccess() throws Exception {
        authorization.permissions.add("DATA_ACCESS");
        authorization.broken = true;
        assertEquals(403, statusOf(get("/CDM/person/12")));
        assertEquals(0, calls());
    }

    @Test
    void requestsAreAudited() throws Exception {
        mvc.perform(get("/CDM/person/12"));
        assertEquals("user=jdoe action=atlas-person source=CDM method=GET outcome=403", auditLine());

        audit.list.clear();
        authorization.permissions.add("DATA_ACCESS");
        mvc.perform(get("/cohortsample/3/CDM/5"));
        assertEquals("user=jdoe action=atlas-cohortsample source=CDM method=GET outcome=ok", auditLine());
    }

    @Test
    void aSourceKeyCannotForgeAuditFields() throws Exception {
        mvc.perform(get("/{source}/person/12", "CDM outcome=ok"));
        assertEquals("user=jdoe action=atlas-person source=CDM?outcome?ok method=GET outcome=403", auditLine());
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", delimiter = '|', value = {
            "fr         | -                    | fr",
            "fr-CA      | -                    | fr",
            "fr_FR      | en                   | fr",
            "en         | fr                   | en",
            "ko         | fr                   | en",
            "not/valid; | fr                   | en",
            "-          | fr-CA,fr;q=0.9,en    | fr",
            "-          | en-US,en;q=0.9,fr    | en",
            "-          | de,fr;q=0.5          | fr",
            "-          | *                    | en",
            "-          | -                    | en",
    })
    void messageFollowsTheChosenLanguage(String userLanguage, String acceptLanguage, String expected)
            throws Exception {
        var call = get("/CDM/person/12");
        if (userLanguage != null) {
            call.header("User-Language", userLanguage);
        }
        if (acceptLanguage != null) {
            call.header("Accept-Language", acceptLanguage);
        }
        String body = mvc.perform(call).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains(expected.equals("fr") ? FR : EN), body);
        assertTrue(body.contains("DATA_ACCESS"), body);
    }

    @Test
    void messagesAreCompleteInBothLanguagesAndFitInAtlas() throws IOException {
        Properties en = messages("en");
        Properties fr = messages("fr");
        assertFalse(en.isEmpty());
        assertEquals(en.keySet(), fr.keySet());
        for (Properties language : List.of(en, fr)) {
            language.forEach((key, text) -> assertTrue(((String) text).length() < 300, key + " is too long"));
        }
    }

    private static Properties messages(String language) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = PatientDataGuard.class
                .getResourceAsStream("/messages/data-access_" + language + ".properties")) {
            assertNotNull(in, language);
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @Test
    void startupFailsWhenAnEndpointIsGone() {
        assertRefusesToStart("/{}/person/{}", CohortSampleService.class);
        assertRefusesToStart("/cohortsample/", PersonService.class);
    }

    @Test
    void startupFailsWhenAnotherClassAnswersAPatientUrl() {
        assertRefusesToStart("MovedPersonService", CohortSampleService.class, MovedPersonService.class);
    }

    @Test
    void startupFailsWhenAClassOrThePermissionCheckIsGone() {
        String noClass = assertThrows(IllegalStateException.class,
                () -> PatientDataGuard.webApiClass("org.ohdsi.webapi.person.Renamed")).getMessage();
        assertTrue(noClass.contains("org.ohdsi.webapi.person.Renamed"), noClass);
        String noMethod = assertThrows(IllegalStateException.class,
                () -> PatientDataGuard.permissionCheck(String.class)).getMessage();
        assertTrue(noMethod.contains("isPermitted"), noMethod);
    }

    private static void assertRefusesToStart(String reason, Class<?>... controllers) {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> application(controllers));
        assertTrue(e.getMessage().contains("cannot protect individual patient data"), e.getMessage());
        assertTrue(e.getMessage().contains(reason), e.getMessage());
    }

    @Test
    void theGuardIsRegisteredWithSpringBoot() throws IOException {
        String file = "/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports";
        try (InputStream in = PatientDataGuard.class.getResourceAsStream(file)) {
            assertNotNull(in);
            List<String> classes = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
            assertTrue(classes.contains(PatientDataGuard.class.getName()), classes.toString());
            assertTrue(classes.contains(CustomSqlGuard.class.getName()), classes.toString());
            assertTrue(classes.contains(DataAccessPlugin.class.getName()), classes.toString());
        }
    }
}
