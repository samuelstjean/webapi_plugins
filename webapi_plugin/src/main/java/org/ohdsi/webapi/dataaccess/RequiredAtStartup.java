package org.ohdsi.webapi.dataaccess;

/**
 * Lets WebAPI's own configuration insist on this plugin. With
 * SPRING_MAIN_SOURCES=org.ohdsi.webapi.dataaccess.RequiredAtStartup, Spring
 * Boot loads this class by name at startup and stops if it cannot find it.
 * The plugin's own startup checks cannot do that: without the jar, nothing of
 * the plugin runs, and WebAPI would start with its endpoints open.
 *
 * It does nothing else. Renaming it breaks the deployments that name it.
 */
public class RequiredAtStartup {
}
