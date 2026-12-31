package com.gxp.appstudio.security;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.service.UserService;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** Loads the person behind the current request. Roles come from the database, so a change works at once. */
@Component
public class CurrentActor {

    private final UserService users;

    public CurrentActor(UserService users) {
        this.users = users;
    }

    public Actor get() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw ApiException.unauthorized("Sign in first.");
        }
        return users.actor(authentication.getName());
    }
}
