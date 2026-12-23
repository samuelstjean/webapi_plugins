package org.ohdsi.webapi.dataaccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.ServletRegistration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NewEndpointWarningTest {

    @EnableWebMvc
    static class Web {
    }

    /** In known-endpoints.txt, though its variable has another name there and a pattern here. */
    @RestController
    static class Known {
        @GetMapping("/{source:.+}/person/{id}")
        String person() {
            return "";
        }
    }

    @RestController
    static class Unknown {
        @GetMapping("/{source}/patients/{id}")
        String patients() {
            return "";
        }

        @PostMapping("/{source}/person/{id}") // a known path, but not with POST
        String change() {
            return "";
        }

        @RequestMapping("/anything")
        String anything() {
            return "";
        }
    }

    private final ListAppender<ILoggingEvent> log = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(NewEndpointWarning.class);

    @BeforeEach
    void capture() {
        log.start();
        logger.addAppender(log);
    }

    @AfterEach
    void release() {
        logger.detachAppender(log);
    }

    private ILoggingEvent start(MockServletContext servlets, Class<?>... controllers) {
        try (AnnotationConfigWebApplicationContext ctx = new AnnotationConfigWebApplicationContext()) {
            ctx.setServletContext(servlets);
            ctx.register(Web.class, NewEndpointWarning.class);
            ctx.register(controllers);
            ctx.refresh();
        }
        assertEquals(1, log.list.size());
        return log.list.get(0);
    }

    @Test
    void saysNothingIsNewWhenAllIsKnown() {
        ILoggingEvent event = start(new MockServletContext(), Known.class);
        assertEquals(Level.INFO, event.getLevel(), event.getFormattedMessage());
    }

    @Test
    void namesEachNewEndpointAsALineForTheList() {
        ILoggingEvent event = start(new MockServletContext(), Known.class, Unknown.class);
        assertEquals(Level.WARN, event.getLevel());
        List<String> lines = event.getFormattedMessage().lines().toList();
        assertTrue(lines.get(0).contains("3 endpoint(s)"), lines.get(0));
        assertEquals(List.of("ANY /anything  # Unknown.anything",
                "GET /{}/patients/{}  # Unknown.patients",
                "POST /{}/person/{}  # Unknown.change"), lines.subList(1, lines.size()));
    }

    @Test
    void namesServletsOfOtherPlugins() {
        ILoggingEvent event = start(withServlet("/trexsql/*"), Known.class);
        assertEquals(Level.WARN, event.getLevel());
        assertTrue(event.getFormattedMessage().contains("SERVLET /trexsql/*  # org.example.Sql"),
                event.getFormattedMessage());
    }

    @Test
    void neverStopsWebApi() {
        ILoggingEvent event = start(new MockServletContext() {
            @Override
            public Map<String, ? extends ServletRegistration> getServletRegistrations() {
                throw new IllegalStateException("broken");
            }
        }, Known.class);
        assertEquals(Level.WARN, event.getLevel());
        assertFalse(event.getFormattedMessage().contains("not reviewed"));
    }

    private static MockServletContext withServlet(String path) {
        ServletRegistration servlet = (ServletRegistration) Proxy.newProxyInstance(
                NewEndpointWarningTest.class.getClassLoader(), new Class<?>[]{ServletRegistration.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getMappings" -> List.of(path);
                    case "getClassName" -> "org.example.Sql";
                    default -> null;
                });
        return new MockServletContext() {
            @Override
            public Map<String, ? extends ServletRegistration> getServletRegistrations() {
                return Map.of("sql", servlet);
            }
        };
    }
}
