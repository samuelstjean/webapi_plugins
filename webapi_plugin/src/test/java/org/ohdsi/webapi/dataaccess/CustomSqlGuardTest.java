package org.ohdsi.webapi.dataaccess;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.ohdsi.webapi.cohortcharacterization.CcController;
import org.ohdsi.webapi.cohortdefinition.CohortDefinitionService;
import org.ohdsi.webapi.cohortdefinition.CohortSampleService;
import org.ohdsi.webapi.feanalysis.FeAnalysisController;
import org.ohdsi.webapi.feanalysis.dto.FeAnalysisDTO;
import org.ohdsi.webapi.person.PersonService;
import org.ohdsi.webapi.security.authz.AuthorizationService;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** The custom SQL guard in a small Spring MVC application, with stand-ins for WebAPI's classes. */
class CustomSqlGuardTest {

    private static final String CUSTOM = "{\"type\":\"CUSTOM_FE\"}";
    private static final String PRESET = "{\"type\":\"PRESET\"}";

    /** What WebAPI's database would hold: number 1 has custom SQL, 2 has not, 3 cannot be read. */
    static class Stored extends StoredAnalyses {
        static boolean mismatch;

        Stored() {
            super(null);
        }

        private static Collection<String> types(long id) {
            if (id == 3) {
                throw new IllegalStateException("database is down");
            }
            return id == 1 ? List.of("PRESET", "CUSTOM_FE") : id == 2 ? List.of("PRESET", "CRITERIA_SET") : List.of();
        }

        @Override
        Collection<String> typesOfAnalyses(Collection<Integer> ids) {
            return ids.stream().flatMap(id -> types(id).stream()).toList();
        }

        @Override
        Collection<String> typesWithDesigns(Collection<String> designs) {
            return designs.contains("select 1") ? List.of("CUSTOM_FE") : List.of("PRESET");
        }

        @Override
        Collection<String> typesInReportedRun(long id) {
            return types(id);
        }

        @Override
        Collection<String> typesInCharacterization(long id) {
            return types(id);
        }

        @Override
        Collection<String> typesInRun(long id) {
            return types(id);
        }

        @Override
        void check() {
            if (mismatch) {
                throw new IllegalArgumentException("no attribute type");
            }
        }
    }

    /** A results endpoint outside the controller the guard knows. */
    @RestController
    static class MovedResults {
        @GetMapping("/cohort-characterization/generation/{run}/rows")
        String rows() {
            return "rows";
        }
    }

    private final ListAppender<ILoggingEvent> audit = new ListAppender<>();
    private AnnotationConfigWebApplicationContext ctx;
    private AuthorizationService authorization;
    private MockMvc mvc;

    @BeforeEach
    void start() {
        Stored.mismatch = false;
        ctx = application(FeAnalysisController.class, CcController.class);
        authorization = ctx.getBean(AuthorizationService.class);
        mvc = MockMvcBuilders.webAppContextSetup(ctx).build();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("jdoe", ""));
        audit.start();
        ((Logger) DataAccessPlugin.AUDIT).addAppender(audit);
    }

    @AfterEach
    void stop() {
        ((Logger) DataAccessPlugin.AUDIT).detachAppender(audit);
        SecurityContextHolder.clearContext();
        ctx.close();
    }

    private static AnnotationConfigWebApplicationContext application(Class<?>... controllers) {
        AnnotationConfigWebApplicationContext context = new AnnotationConfigWebApplicationContext();
        context.setServletContext(new MockServletContext());
        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor()); // as WebAPI does
        context.register(PatientDataGuardTest.Web.class, PatientDataGuardTest.Errors.class, AuthorizationService.class,
                PersonService.class, CohortSampleService.class, CohortDefinitionService.class, Stored.class,
                PatientDataGuard.class, CustomSqlGuard.class);
        context.register(controllers);
        context.refresh();
        return context;
    }

    private MockHttpServletResponse send(String method, String url, String body) throws Exception {
        var call = request(HttpMethod.valueOf(method), url);
        if (body != null) {
            call.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(call).andReturn().getResponse();
    }

    private int calls() {
        return ctx.getBean(FeAnalysisController.class).calls + ctx.getBean(CcController.class).calls
                + ctx.getBean(CohortDefinitionService.class).calls;
    }

    private static String body(String kind) {
        return switch (kind) {
            case "custom" -> CUSTOM;
            case "preset" -> PRESET;
            case "untyped" -> "{}";
            case "design+custom" -> "{\"featureAnalyses\":[" + PRESET + "," + CUSTOM + "]}";
            case "design" -> "{\"featureAnalyses\":[" + PRESET + ",{\"type\":\"CRITERIA_SET\"}]}";
            case "empty design" -> "{}";
            case "preset over 1" -> "{\"id\":1,\"type\":\"PRESET\"}";
            case "preset over 2" -> "{\"id\":2,\"type\":\"PRESET\"}";
            case "disguised" -> "{\"featureAnalyses\":[{\"type\":\"PRESET\",\"design\":\"select 1\"}]}";
            case "using 1" -> "{\"featureAnalyses\":[{\"id\":2},{\"id\":1,\"type\":\"PRESET\"}]}";
            case "using 2" -> "{\"featureAnalyses\":[{\"id\":2,\"type\":\"PRESET\"}]}";
            case "using none" -> "{}";
            case "over 1" -> "{\"id\":1,\"featureAnalyses\":[]}";
            default -> null;
        };
    }

    @ParameterizedTest
    @CsvSource({
            "POST, /feature-analysis,                                         custom",
            "POST, /feature-analysis/,                                        custom",
            "POST, /feature-analysis,                                         untyped",
            "POST, /feature-analysis,                                         preset over 1",
            "POST, /cohort-characterization/import,                           disguised",
            "POST, /cohort-characterization,                                  using 1",
            "POST, /cohort-characterization,                                  over 1",
            "PUT,  /cohort-characterization/2,                                using 1",
            "PUT,  /cohort-characterization/1,                                using 2",
            "PUT,  /feature-analysis/2,                                       custom",
            "PUT,  /feature-analysis/1,                                       preset",
            "PUT,  /feature-analysis/1/,                                      preset",
            "PUT,  /feature-analysis/3,                                       preset",
            "GET,  /feature-analysis/1/copy,                                  -",
            "HEAD, /feature-analysis/1/copy,                                  -",
            "POST, /cohort-characterization/import,                           design+custom",
            "POST, /cohort-characterization/1/generation/CDM,                 -",
            "POST, /cohort-characterization/1/generation/CDM/,                -",
            "POST, /cohort-characterization/3/generation/CDM,                 -",
            "GET,  /cohort-characterization/generation/1/result,              -",
            "GET,  /cohort-characterization/generation/1/result/,             -",
            "GET,  /cohort-characterization/generation/3/result,              -",
            "POST, /cohort-characterization/generation/1/result,              -",
            "POST, /cohort-characterization/generation/1/result/export,       -",
            "GET,  /cohort-characterization/generation/1/temporalresult,      -",
            "GET,  /cohort-characterization/generation/1/explore/prevalence/1/2/3, -",
            "GET,  /cohortdefinition/7/report/CDM/demographics?ccGenerateId=1, -",
            "GET,  /cohortdefinition/7/report/CDM/demographics/?ccGenerateId=1, -",
            "GET,  /cohortdefinition/7/report/CDM/demographics?ccGenerateId=3, -",
    })
    void customSqlIsRefusedToEveryone(String method, String url, String kind) throws Exception {
        authorization.permissions.addAll(List.of("create:feature-analysis", "DATA_ACCESS", "*"));
        assertEquals(403, send(method, url, body(kind)).getStatus());
        assertEquals(0, calls(), "WebAPI's method must not run");
        assertEquals(1, audit.list.size(), "one audit line per request");
        assertTrue(audit.list.get(0).getFormattedMessage().contains("action=atlas-custom-sql"));
        assertTrue(audit.list.get(0).getFormattedMessage().endsWith("method=" + method + " outcome=403"));
    }

    @ParameterizedTest
    @CsvSource({
            "POST,   /feature-analysis,                                   preset",
            "POST,   /feature-analysis,                                   preset over 2",
            "POST,   /cohort-characterization,                            using 2",
            "POST,   /cohort-characterization,                            using none",
            "PUT,    /cohort-characterization/2,                          using 2",
            "GET,    /cohort-characterization/1/generation,               -",
            "PUT,    /feature-analysis/2,                                 preset",
            "GET,    /feature-analysis/1,                                 -",
            "DELETE, /feature-analysis/1,                                 -",
            "GET,    /feature-analysis/2/copy,                            -",
            "GET,    /feature-analysis/99/copy,                           -",
            "POST,   /cohort-characterization/import,                     design",
            "POST,   /cohort-characterization/import,                     empty design",
            "POST,   /cohort-characterization/2/generation/CDM,           -",
            "DELETE, /cohort-characterization/1/generation/CDM,           -",
            "GET,    /cohort-characterization/generation/1,               -",
            "GET,    /cohort-characterization/generation/1/design,        -",
            "GET,    /cohort-characterization/generation/2/result,        -",
            "POST,   /cohort-characterization/generation/2/result/export, -",
            "GET,    /cohortdefinition/7/report/CDM/demographics?ccGenerateId=2, -",
    })
    void otherAnalysesAreNotAffected(String method, String url, String kind) throws Exception {
        assertEquals(200, send(method, url, body(kind)).getStatus());
        assertTrue(audit.list.isEmpty());
    }

    @Test
    void theRefusalSpeaksOfCustomSqlInTheChosenLanguage() throws Exception {
        for (String language : List.of("fr", "en")) {
            String sent = mvc.perform(request(HttpMethod.POST, "/feature-analysis").header("User-Language", language)
                            .contentType(MediaType.APPLICATION_JSON).content(CUSTOM))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(sent.contains(language.equals("fr") ? "analyses SQL personnalisées" : "Custom SQL analyses"), sent);
        }
    }

    @Test
    void theErrorOfACustomRunIsHidden() throws Exception {
        authorization.permissions.add("DATA_ACCESS");
        for (String url : List.of("/cohort-characterization/generation/1", "/cohort-characterization/9/generation")) {
            String shown = mvc.perform(request(HttpMethod.GET, url).header("User-Language", "fr"))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertFalse(shown.contains("Jane Doe"), shown);
            assertTrue(shown.contains("Cette exécution a échoué"), shown);
        }
        assertTrue(send("GET", "/cohort-characterization/9/generation", null).getContentAsString()
                .contains("disk full"));
    }

    @Test
    void theDesignOfARunIsReadAsWebApiStoresIt() throws IOException {
        StoredAnalyses stored = new StoredAnalyses(null);
        assertEquals(List.of("PRESET", "CUSTOM_FE"), stored.typesInDesign(body("design+custom")));
        assertEquals(Collections.singletonList(null), stored.typesInDesign("{\"featureAnalyses\":[{}]}"));
        assertEquals(Collections.singletonList(null), stored.typesInDesign("{\"name\":\"no list\"}"));
        assertEquals(List.of(), stored.typesInDesign("{\"featureAnalyses\":[]}"));
        assertThrows(IOException.class, () -> stored.typesInDesign("not json"));
    }

    @Test
    void theClassesReadByTheHandlersAreChecked() {
        CustomSqlGuard guard = ctx.getBean(CustomSqlGuard.class);
        guard.requireBodies(Map.of("POST /feature-analysis", FeAnalysisDTO.class));
        String reason = assertThrows(IllegalStateException.class,
                () -> guard.requireBodies(Map.of("POST /feature-analysis", String.class))).getMessage();
        assertTrue(reason.contains("POST /feature-analysis"), reason);
    }

    @Test
    void startupFailsWhenWebApiHasChanged() {
        assertRefusesToStart("/feature-analysis", CcController.class);
        assertRefusesToStart("/cohort-characterization/import", FeAnalysisController.class);
        assertRefusesToStart("MovedResults", FeAnalysisController.class, CcController.class, MovedResults.class);
        Stored.mismatch = true;
        assertRefusesToStart("no attribute type", FeAnalysisController.class, CcController.class);
    }

    private static void assertRefusesToStart(String reason, Class<?>... controllers) {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> application(controllers),
                Arrays.toString(controllers));
        assertTrue(e.getMessage().contains(reason), e.getMessage());
    }
}
