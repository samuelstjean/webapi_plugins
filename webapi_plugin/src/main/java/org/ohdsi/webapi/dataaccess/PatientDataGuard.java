package org.ohdsi.webapi.dataaccess;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Requires the DATA_ACCESS permission for WebAPI's own endpoints that show
 * individual patients, which WebAPI opens to anyone who can read the source:
 * patient profiles and cohort samples. It covers Atlas and direct API calls
 * alike, and comes on top of WebAPI's own checks, which still apply.
 *
 * Requests are recognised by the controller class that would answer them, not
 * by their URL, so no spelling of the URL gets around the check. If a WebAPI
 * upgrade moves or renames these endpoints, WebAPI refuses to start rather
 * than run without the protection.
 *
 * The refusal is in French or English, following the language chosen in Atlas.
 */
@AutoConfiguration
@Lazy(false) // the startup check must run even if WebAPI creates its beans lazily
public class PatientDataGuard implements WebMvcConfigurer, HandlerInterceptor, SmartInitializingSingleton {

    private static final String PERMISSION = "DATA_ACCESS";
    private static final String MESSAGE = "patient-data.refused";
    private static final String USER_LANGUAGE = "User-Language"; // sent by Atlas with every request

    private static final Logger LOG = LoggerFactory.getLogger(PatientDataGuard.class);

    private static final String AUTHORIZATION_SERVICE = "org.ohdsi.webapi.security.authz.AuthorizationService";
    private static final List<Locale> LANGUAGES = List.of(Locale.ENGLISH, Locale.FRENCH);

    /**
     * A WebAPI controller showing individual patients. paths are the URLs it is
     * known to answer, with every path variable written {}.
     */
    private record Guarded(Class<?> controller, String action, Set<String> paths) {
    }

    private final ApplicationContext ctx;
    private final List<Guarded> guarded;
    private final Method isPermitted;

    public PatientDataGuard(ApplicationContext ctx) {
        this.ctx = ctx;
        this.guarded = List.of(
                new Guarded(webApiClass("org.ohdsi.webapi.person.PersonService"), "atlas-person",
                        Set.of("/{}/person/{}")),
                new Guarded(webApiClass("org.ohdsi.webapi.cohortdefinition.CohortSampleService"), "atlas-cohortsample",
                        Set.of("/cohortsample/{}/{}", "/cohortsample/{}/{}/{}", "/cohortsample/{}/{}/{}/refresh")));
        this.isPermitted = permissionCheck(webApiClass(AUTHORIZATION_SERVICE));
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).order(Ordered.HIGHEST_PRECEDENCE);
    }

    // ---------------------------------------------------------------- each request

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Guarded target = guardedBy(handler);
        if (target != null && !mayViewPatients()) {
            audit(target.action(), request, "403");
            throw refusal(request, MESSAGE);
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        Guarded target = guardedBy(handler);
        if (target != null) {
            audit(target.action(), request, outcome(response, ex));
        }
    }

    static String outcome(HttpServletResponse response, Exception ex) {
        int status = response.getStatus();
        return ex != null ? "error" : status < 400 ? "ok" : Integer.toString(status);
    }

    private Guarded guardedBy(Object handler) {
        if (handler instanceof HandlerMethod method) {
            for (Guarded candidate : guarded) {
                if (candidate.controller().isAssignableFrom(method.getBeanType())) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /** isPermitted('DATA_ACCESS'), as in @PreAuthorize. If the check itself fails, the answer is no. */
    boolean mayViewPatients() {
        try {
            return Boolean.TRUE.equals(
                    isPermitted.invoke(ctx.getBean(isPermitted.getDeclaringClass()), PERMISSION));
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.error("WebAPI Data Access: could not check the {} permission; access refused.", PERMISSION, e);
            return false;
        }
    }

    static void audit(String action, HttpServletRequest request, String outcome) {
        DataAccessPlugin.AUDIT.info("user={} action={} source={} method={} outcome={}",
                DataAccessPlugin.currentUser(), action, DataAccessPlugin.auditSource(request),
                request.getMethod(), outcome);
    }

    // ---------------------------------------------------------------- message

    static AccessDeniedException refusal(HttpServletRequest request, String message) {
        return new AccessDeniedException(text(request, message));
    }

    static String text(HttpServletRequest request, String message) {
        return ResourceBundle.getBundle("messages/data-access", language(request),
                PatientDataGuard.class.getClassLoader()).getString(message);
    }

    /** The language chosen in Atlas, else the browser's or client's, else English. */
    private static Locale language(HttpServletRequest request) {
        String wanted = Stream.of(USER_LANGUAGE, HttpHeaders.ACCEPT_LANGUAGE)
                .map(request::getHeader).filter(StringUtils::hasText).findFirst().orElse("en");
        try {
            Locale match = Locale.lookup(Locale.LanguageRange.parse(wanted.trim().replace('_', '-')), LANGUAGES);
            return match == null ? Locale.ENGLISH : match;
        } catch (IllegalArgumentException e) { // not a language list
            return Locale.ENGLISH;
        }
    }

    // ---------------------------------------------------------------- startup check

    @Override
    public void afterSingletonsInstantiated() {
        Set<String> paths = new HashSet<>();
        guarded.forEach(g -> paths.addAll(g.paths()));
        requireAnswered(ctx, paths, paths::contains, method -> guardedBy(method) != null);
        LOG.info("WebAPI Data Access: patient profiles and cohort samples require the {} permission.", PERMISSION);
    }

    /** Every one of these paths must be answered by a guarded controller, and no known path by another one. */
    static void requireAnswered(ApplicationContext ctx, Set<String> paths, Predicate<String> known,
                                Predicate<HandlerMethod> guarded) {
        Set<String> missing = new HashSet<>(paths);
        for (RequestMappingHandlerMapping mapping : ctx.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
            mapping.getHandlerMethods().forEach((info, method) -> {
                for (String pattern : info.getPatternValues()) {
                    String path = normalized(pattern);
                    if (guarded.test(method)) {
                        missing.remove(path);
                    } else if (known.test(path)) {
                        throw unprotected(pattern + " is now answered by " + method.getBeanType().getName());
                    }
                }
            });
        }
        if (!missing.isEmpty()) {
            throw unprotected("WebAPI no longer answers " + missing + " where expected");
        }
    }

    /** A URL pattern with every variable written {}, and no trailing slash. */
    static String normalized(String pattern) {
        return pattern.replaceAll("\\{[^/]*}", "{}").replaceAll("(?<=.)/$", "");
    }

    static Class<?> webApiClass(String name) {
        try {
            return Class.forName(name, false, PatientDataGuard.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw unprotected("WebAPI has no class " + name);
        }
    }

    static Method permissionCheck(Class<?> authorizationService) {
        try {
            Method method = authorizationService.getMethod("isPermitted", String.class);
            if (method.getReturnType() == boolean.class) {
                return method;
            }
        } catch (NoSuchMethodException e) {
            // reported below
        }
        throw unprotected(authorizationService.getName() + " has no method boolean isPermitted(String)");
    }

    static IllegalStateException unprotected(String reason) {
        return new IllegalStateException("WebAPI Data Access cannot protect individual patient data: " + reason
                + ". This plugin does not match this WebAPI version; WebAPI will not start until the plugin"
                + " is updated (see PatientDataGuard and CustomSqlGuard).");
    }
}
