package org.ohdsi.webapi.dataaccess;

import jakarta.servlet.ServletContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.RequestMappingInfoHandlerMapping;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * At startup, warns about endpoints nobody has looked at yet: those a WebAPI
 * upgrade, another plugin or a setting added since known-endpoints.txt was
 * written. PatientDataGuard and CustomSqlGuard only protect the endpoints they
 * know, so a person must check whether a new one shows too much.
 *
 * It only warns. It blocks nothing and never keeps WebAPI from starting.
 */
@AutoConfiguration
@Lazy(false) // the check must run even if WebAPI creates its beans lazily
public class NewEndpointWarning implements SmartInitializingSingleton {

    static final String KNOWN = "known-endpoints.txt";

    private static final Logger LOG = LoggerFactory.getLogger(NewEndpointWarning.class);

    private final WebApplicationContext ctx;

    public NewEndpointWarning(WebApplicationContext ctx) {
        this.ctx = ctx;
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            Map<String, String> unknown = endpoints();
            unknown.keySet().removeAll(known());
            if (unknown.isEmpty()) {
                LOG.info("WebAPI Data Access: no new WebAPI endpoints.");
                return;
            }
            LOG.warn("WebAPI Data Access: {} endpoint(s) not reviewed yet. They are NOT blocked. Check that they do not"
                            + " show individual patients or run users' SQL, then add these lines to the plugin's {}:\n{}",
                    unknown.size(), KNOWN, unknown.entrySet().stream()
                            .map(e -> e.getKey() + "  # " + e.getValue()).collect(Collectors.joining("\n")));
        } catch (IOException | RuntimeException e) {
            LOG.warn("WebAPI Data Access: could not check for new WebAPI endpoints.", e);
        }
    }

    /** Every endpoint, as "GET /source/{}", with what answers it. The plugin's own are left out. */
    private Map<String, String> endpoints() {
        Map<String, String> found = new TreeMap<>();
        for (RequestMappingInfoHandlerMapping mapping
                : ctx.getBeansOfType(RequestMappingInfoHandlerMapping.class).values()) {
            mapping.getHandlerMethods().forEach((info, method) -> {
                if (method.getBeanType() != DataAccessPlugin.class) {
                    add(found, info, method);
                }
            });
        }
        // Another plugin can also answer requests with a servlet of its own, as Trex does.
        ServletContext servlets = ctx.getServletContext();
        if (servlets != null) {
            servlets.getServletRegistrations().values().forEach(servlet -> servlet.getMappings()
                    .forEach(path -> found.put("SERVLET " + path, String.valueOf(servlet.getClassName()))));
        }
        return found;
    }

    private static void add(Map<String, String> found, RequestMappingInfo info, HandlerMethod method) {
        Set<RequestMethod> verbs = info.getMethodsCondition().getMethods();
        for (String pattern : info.getPatternValues()) {
            String path = PatientDataGuard.normalized(pattern);
            String handler = method.getBeanType().getSimpleName() + "." + method.getMethod().getName();
            if (verbs.isEmpty()) {
                found.put("ANY " + path, handler);
            }
            verbs.forEach(verb -> found.put(verb + " " + path, handler));
        }
    }

    /** The reviewed endpoints, one per line; anything after a # is a comment. */
    private static Set<String> known() throws IOException {
        try (InputStream in = NewEndpointWarning.class.getResourceAsStream("/" + KNOWN)) {
            if (in == null) {
                throw new IOException(KNOWN + " is missing from the plugin's jar");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(line -> line.replaceFirst("#.*", "").strip())
                    .filter(line -> !line.isEmpty()).collect(Collectors.toSet());
        }
    }
}
