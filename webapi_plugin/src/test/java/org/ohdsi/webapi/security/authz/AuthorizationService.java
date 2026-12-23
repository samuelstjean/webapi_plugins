package org.ohdsi.webapi.security.authz;

import java.util.HashSet;
import java.util.Set;

/** Test stand-in for WebAPI's class of the same name. */
public class AuthorizationService {
    public final Set<String> permissions = new HashSet<>();
    public boolean broken;

    public boolean isPermitted(String permission) {
        if (broken) {
            throw new IllegalStateException("database is down");
        }
        return permissions.contains(permission) || permissions.contains("*");
    }
}
