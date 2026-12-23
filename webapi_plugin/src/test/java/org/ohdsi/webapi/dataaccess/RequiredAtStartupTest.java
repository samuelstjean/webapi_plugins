package org.ohdsi.webapi.dataaccess;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The name is written out, not taken from the class: deployments have it in their configuration. */
class RequiredAtStartupTest {

    private static final String DOCUMENTED = "org.ohdsi.webapi.dataaccess.RequiredAtStartup";

    static class Application {
    }

    private static void start(String required) {
        new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE)
                .run("--spring.main.sources=" + required, "--spring.main.banner-mode=off").close();
    }

    @Test
    void startsWhenThePluginIsThere() {
        assertDoesNotThrow(() -> start(DOCUMENTED));
    }

    @Test
    void refusesToStartWhenItIsNot() {
        assertThrows(RuntimeException.class, () -> start(DOCUMENTED + "Missing"));
    }
}
