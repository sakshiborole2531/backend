package com.gxp.appstudio.web;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.security.TokenService;
import com.gxp.appstudio.service.NotificationService;
import com.gxp.appstudio.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    public record Login(@NotBlank @Size(max = 80) String userId, @NotBlank @Size(max = 200) String password) {
    }

    public record NewPassword(@NotBlank @Size(max = 200) String current, @NotBlank @Size(max = 200) String next) {
    }

    public record Me(String id, String name, String email, List<String> roles, Set<String> permissions, boolean mustChangePassword) {
    }

    public record Session(String token, Instant expiresAt, Me user) {
    }

    private final UserService users;
    private final TokenService tokens;
    private final CurrentActor current;
    private final NotificationService notifications;

    public AuthController(UserService users, TokenService tokens, CurrentActor current, NotificationService notifications) {
        this.users = users;
        this.tokens = tokens;
        this.current = current;
        this.notifications = notifications;
    }

    private Session session(String id) {
        Actor actor = users.actor(id);
        UserAccount user = actor.user();
        TokenService.Token token = tokens.issue(user);
        return new Session(token.value(), token.expiresAt(), me(actor));
    }

    private static Me me(Actor actor) {
        return new Me(actor.id(), actor.user().name, actor.user().email, actor.roles(), actor.permissions(), actor.user().mustChangePassword);
    }

    @PostMapping("/login")
    public Session login(@Valid @RequestBody Login login, HttpServletRequest request) {
        String id = login.userId().strip().toLowerCase(Locale.ROOT);
        UserService.SignIn result = users.verify(id, login.password(), request.getRemoteAddr(), true);
        if (result == UserService.SignIn.LOCKED) {
            throw ApiException.unauthorized("The account is locked after too many failed attempts. Ask your administrator to reset the password.");
        }
        if (result != UserService.SignIn.OK) {
            throw ApiException.unauthorized("The user ID or password is not correct.");
        }
        return session(id);
    }

    /** Renews the sign-in while the person is active. */
    @PostMapping("/refresh")
    public Session refresh() {
        return session(current.get().id());
    }

    @GetMapping("/me")
    public Me me() {
        return me(current.get());
    }

    @PostMapping("/password")
    public Session changePassword(@Valid @RequestBody NewPassword change) {
        String id = current.get().id();
        users.changePassword(id, change.current(), change.next());
        return session(id);
    }

    /** Ends every open sign-in of this person. */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() {
        users.signOut(current.get());
    }
}
