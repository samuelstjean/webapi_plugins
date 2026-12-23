package org.ohdsi.webapi.dataaccess;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.PropertyAccessorFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Disables custom SQL feature analyses for everyone, administrators included.
 * Their author writes the query, and WebAPI runs it with the source's database
 * account and shows what it selects as it is: see the README for the risks and
 * what to settle before allowing them again. Refused:
 *
 * - creating, importing, editing or copying such an analysis;
 * - creating, importing, changing or running a characterization that contains one: the
 *   characterization's parameters are pasted into the SQL;
 * - seeing the results of a run that contained one, or why it failed: the
 *   database's error message can quote a patient's data.
 *
 * Reading the design of one and deleting it stay possible.
 *
 * WebAPI's built-in analyses and those made of criteria only count, and are not
 * affected. An analysis of any other type, or that cannot be checked, is
 * treated as custom SQL.
 *
 * What is sent is checked once WebAPI has read it (RequestBodyAdvice), so that
 * both see the same thing. What is stored is checked before WebAPI's method
 * runs. As in PatientDataGuard, WebAPI refuses to start if an upgrade moved or
 * changed what this relies on. It cannot notice a new endpoint that does the
 * same things: look for those when upgrading.
 */
@AutoConfiguration(after = PatientDataGuard.class)
@Lazy(false) // the startup check must run even if WebAPI creates its beans lazily
@ControllerAdvice
public class CustomSqlGuard extends RequestBodyAdviceAdapter
        implements ResponseBodyAdvice<Object>, WebMvcConfigurer, HandlerInterceptor, SmartInitializingSingleton {

    private static final Logger LOG = LoggerFactory.getLogger(CustomSqlGuard.class);

    private static final String MESSAGE = "custom-sql.refused";
    private static final String ERROR_HIDDEN = "custom-sql.error-hidden";
    private static final String ACTION = "atlas-custom-sql";

    /** The analysis types whose SQL WebAPI writes itself. */
    private static final Set<String> SAFE_TYPES = Set.of("PRESET", "CRITERIA_SET");

    private static final String EDIT = "/feature-analysis/{}";
    private static final String COPY = "/feature-analysis/{}/copy";
    private static final String CHARACTERIZATION = "/cohort-characterization/{}";
    private static final String RUN = "/cohort-characterization/{}/generation/{}";
    private static final String OF_A_RUN = "/cohort-characterization/generation/{}/";
    private static final String RUN_DESIGN = OF_A_RUN + "design";
    /**
     * Reads the results of any run too, by analysis number. It expects those of
     * built-in analyses, but custom ones are numbered from 1 and can match.
     */
    private static final String DEMOGRAPHICS = "/cohortdefinition/{}/report/{}/demographics";

    /** The URLs this guard relies on: WebAPI must still answer them. */
    private static final Set<String> PATHS = Set.of("/feature-analysis", EDIT, COPY,
            "/cohort-characterization", CHARACTERIZATION, "/cohort-characterization/import", RUN, OF_A_RUN + "result", OF_A_RUN + "result/export",
            OF_A_RUN + "temporalresult", OF_A_RUN + "explore/prevalence/{}/{}/{}", DEMOGRAPHICS);

    private final ApplicationContext ctx;
    private final StoredAnalyses stored;
    private final Set<Class<?>> controllers;
    private final Class<?> analysis;
    private final Class<?> importedDesign;
    private final Class<?> characterization;
    private final Class<?> run;
    /** What these handlers read from the request, which is what gets checked. */
    private final Map<String, Class<?>> bodies;

    public CustomSqlGuard(ApplicationContext ctx, StoredAnalyses stored) {
        this.ctx = ctx;
        this.stored = stored;
        this.controllers = Set.of(
                PatientDataGuard.webApiClass("org.ohdsi.webapi.feanalysis.FeAnalysisController"),
                PatientDataGuard.webApiClass("org.ohdsi.webapi.cohortcharacterization.CcController"),
                PatientDataGuard.webApiClass("org.ohdsi.webapi.cohortdefinition.CohortDefinitionService"));
        this.analysis = PatientDataGuard.webApiClass("org.ohdsi.webapi.feanalysis.dto.FeAnalysisDTO");
        this.importedDesign = PatientDataGuard.webApiClass("org.ohdsi.webapi.cohortcharacterization.dto.CcExportDTO");
        this.characterization = PatientDataGuard.webApiClass(
                "org.ohdsi.webapi.cohortcharacterization.dto.CohortCharacterizationDTO");
        this.run = PatientDataGuard.webApiClass("org.ohdsi.webapi.common.generation.CommonGenerationDTO");
        this.bodies = Map.of(
                "POST /feature-analysis", analysis,
                "PUT " + EDIT, analysis,
                "POST /cohort-characterization", characterization,
                "PUT " + CHARACTERIZATION, characterization,
                "POST /cohort-characterization/import", importedDesign);
        requireProperties(analysis, "id", "type", "design");
        requireProperties(importedDesign, "featureAnalyses");
        requireProperties(characterization, "id", "featureAnalyses");
        requireProperties(run, "id", "exitMessage");
    }

    @Bean
    @ConditionalOnMissingBean
    static StoredAnalyses storedAnalyses(ApplicationContext ctx) {
        return new StoredAnalyses(ctx);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).order(Ordered.HIGHEST_PRECEDENCE);
    }

    // ---------------------------------------------------------------- what is stored

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (isGuarded(handler) && involvesStoredCustomSql(request)) {
            throw refused(request);
        }
        return true;
    }

    private boolean involvesStoredCustomSql(HttpServletRequest request) {
        String path = PatientDataGuard.normalized((String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        if (path.equals(COPY) || path.equals(EDIT) && request.getMethod().equals("PUT")) {
            return anyCustomSql(id -> stored.typesOfAnalyses(List.of(Math.toIntExact(id))), variable(request, "id"));
        }
        if (path.equals(RUN) && request.getMethod().equals("POST")
                || path.equals(CHARACTERIZATION) && request.getMethod().equals("PUT")) {
            return anyCustomSql(stored::typesInCharacterization, variable(request, "id"));
        }
        if (path.startsWith(OF_A_RUN) && !path.equals(RUN_DESIGN)) {
            return anyCustomSql(stored::typesInRun, variable(request, "generationId"));
        }
        if (path.equals(DEMOGRAPHICS)) {
            return anyCustomSql(stored::typesInReportedRun, request.getParameter("ccGenerateId"));
        }
        return false;
    }

    private interface Lookup {
        Collection<?> types(long id) throws Exception;
    }

    private static String variable(HttpServletRequest request, String name) {
        return (String) ((Map<?, ?>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)).get(name);
    }

    private static boolean anyCustomSql(Lookup lookup, Object id) {
        try {
            return lookup.types(Long.parseLong(String.valueOf(id))).stream()
                    .anyMatch(CustomSqlGuard::isCustomSql);
        } catch (Exception e) {
            LOG.error("WebAPI Data Access: a check for custom SQL failed; treated as if there was some.", e);
            return true;
        }
    }

    private static boolean isCustomSql(Object type) {
        return !SAFE_TYPES.contains(String.valueOf(type));
    }

    // ---------------------------------------------------------------- what is sent

    @Override
    public boolean supports(MethodParameter parameter, Type type, Class<? extends HttpMessageConverter<?>> converter) {
        return isGuarded(parameter.getContainingClass());
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage message, MethodParameter parameter, Type type,
                                Class<? extends HttpMessageConverter<?>> converter) {
        if (containsCustomSql(body)) {
            throw refused(currentRequest());
        }
        return body;
    }

    private boolean containsCustomSql(Object body) {
        if (analysis.isInstance(body)) {
            // WebAPI saves over the stored analysis with this id, even on creation
            Object id = property(body, "id");
            return isCustomSql(property(body, "type")) || id != null && storedAsCustomSql(List.of(body));
        }
        if (importedDesign.isInstance(body)) {
            // WebAPI looks for a built-in analysis by its design alone, and could find custom SQL
            Collection<?> analyses = analyses(body);
            return analyses.stream().anyMatch(a -> isCustomSql(property(a, "type")))
                    || anyCustomSql(none -> stored.typesWithDesigns(analyses.stream().map(a -> property(a, "design"))
                            .filter(String.class::isInstance).map(String.class::cast).toList()), 0);
        }
        if (characterization.isInstance(body)) {
            // the types sent here are the client's word: only the ids count
            Object id = property(body, "id");
            return storedAsCustomSql(analyses(body))
                    || id != null && anyCustomSql(stored::typesInCharacterization, id);
        }
        return false;
    }

    private boolean storedAsCustomSql(Collection<?> analyses) {
        return anyCustomSql(none -> stored.typesOfAnalyses(
                analyses.stream().map(a -> (Integer) property(a, "id")).toList()), 0);
    }

    private static Collection<?> analyses(Object design) {
        Collection<?> analyses = (Collection<?>) property(design, "featureAnalyses");
        return analyses == null ? List.of() : analyses;
    }

    private static Object property(Object bean, String name) {
        return PropertyAccessorFactory.forBeanPropertyAccess(bean).getPropertyValue(name);
    }

    // ---------------------------------------------------------------- error messages of runs

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converter) {
        return isGuarded(returnType.getContainingClass());
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request,
                                  ServerHttpResponse response) {
        if (run.isInstance(body)) {
            hideError(body);
        } else if (body instanceof Collection<?> items) {
            items.stream().filter(run::isInstance).forEach(this::hideError);
        }
        return body;
    }

    private void hideError(Object failedRun) {
        if (StringUtils.hasText((String) property(failedRun, "exitMessage"))
                && anyCustomSql(stored::typesInRun, property(failedRun, "id"))) {
            PropertyAccessorFactory.forBeanPropertyAccess(failedRun)
                    .setPropertyValue("exitMessage", PatientDataGuard.text(currentRequest(), ERROR_HIDDEN));
        }
    }

    // ---------------------------------------------------------------- both

    private static AccessDeniedException refused(HttpServletRequest request) {
        PatientDataGuard.audit(ACTION, request, "403");
        return PatientDataGuard.refusal(request, MESSAGE);
    }

    private static HttpServletRequest currentRequest() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
    }

    private boolean isGuarded(Object handler) {
        return handler instanceof HandlerMethod method && isGuarded(method.getBeanType());
    }

    private boolean isGuarded(Class<?> controller) {
        return controllers.stream().anyMatch(c -> c.isAssignableFrom(controller));
    }

    // ---------------------------------------------------------------- startup check

    @Override
    public void afterSingletonsInstantiated() {
        PatientDataGuard.requireAnswered(ctx, PATHS,
                path -> PATHS.contains(path) || path.startsWith(OF_A_RUN), this::isGuarded);
        requireBodies(bodies);
        try {
            stored.check();
        } catch (RuntimeException e) {
            throw PatientDataGuard.unprotected("the types of stored analyses cannot be read (" + e.getMessage() + ")");
        }
        LOG.info("WebAPI Data Access: custom SQL analyses are disabled.");
    }

    /** These handlers must still read the classes whose contents are checked. */
    void requireBodies(Map<String, Class<?>> required) {
        Map<String, Class<?>> missing = new HashMap<>(required);
        for (RequestMappingHandlerMapping mapping : ctx.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
            mapping.getHandlerMethods().forEach((info, method) -> info.getMethodsCondition().getMethods().forEach(
                    verb -> info.getPatternValues().forEach(pattern -> {
                        String handler = verb + " " + PatientDataGuard.normalized(pattern);
                        Class<?> expected = required.get(handler);
                        if (expected != null && Arrays.stream(method.getMethodParameters()).anyMatch(p ->
                                p.hasParameterAnnotation(RequestBody.class)
                                        && expected.isAssignableFrom(p.getParameterType()))) {
                            missing.remove(handler);
                        }
                    })));
        }
        if (!missing.isEmpty()) {
            throw PatientDataGuard.unprotected("these no longer read what is checked: " + missing);
        }
    }

    private static void requireProperties(Class<?> type, String... names) {
        for (String name : names) {
            if (BeanUtils.getPropertyDescriptor(type, name) == null) {
                throw PatientDataGuard.unprotected(type.getName() + " has no property " + name);
            }
        }
    }
}
