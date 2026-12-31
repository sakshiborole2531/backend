package com.gxp.appstudio.security;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.UserAccount;
import java.util.List;
import java.util.Set;

/** The signed-in person with the roles and permissions that are valid now. */
public record Actor(UserAccount user, Set<String> permissions) {

    public String id() {
        return user.id;
    }

    public List<String> roles() {
        return List.copyOf(user.roles);
    }

    public boolean may(String permission) {
        return permissions.contains(permission);
    }

    public void require(String permission) {
        if (!may(permission)) {
            throw ApiException.denied(String.join(", ", user.roles) + " cannot do this. It needs the permission " + permission + ".");
        }
    }

    public void requireAny(String... wanted) {
        if (Set.of(wanted).stream().noneMatch(this::may)) {
            throw ApiException.denied(String.join(", ", user.roles) + " cannot do this. It needs one of the permissions " + String.join(", ", wanted) + ".");
        }
    }
}
