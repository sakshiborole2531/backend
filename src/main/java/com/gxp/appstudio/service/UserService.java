package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.config.AppStudioProperties;
import com.gxp.appstudio.domain.LoginEvent;
import com.gxp.appstudio.domain.LoginEventRepository;
import com.gxp.appstudio.domain.Role;
import com.gxp.appstudio.domain.RoleRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.domain.UserAccountRepository;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Accounts, passwords and roles. */
@Service
public class UserService {

    public static final String MANAGE = "user.manage";
    private static final String ACTIVE = "Active";
    private static final String LOCKED = "Locked";
    private static final int BCRYPT_BYTES = 72;

    public enum SignIn { OK, WRONG, LOCKED }

    public record Change(String name, String employeeId, String email, Set<String> roles, String reason) {
    }

    private final UserAccountRepository users;
    private final RoleRepository roles;
    private final LoginEventRepository logins;
    private final PasswordEncoder encoder;
    private final AuditService audit;
    private final Clock clock;
    private final AppStudioProperties properties;
    /** Compared when the user does not exist, so the answer takes as long as for a real account. */
    private final String unknown;

    public UserService(UserAccountRepository users, RoleRepository roles, LoginEventRepository logins, PasswordEncoder encoder, AuditService audit, Clock clock, AppStudioProperties properties) {
        this.users = users;
        this.roles = roles;
        this.logins = logins;
        this.encoder = encoder;
        this.audit = audit;
        this.clock = clock;
        this.properties = properties;
        this.unknown = encoder.encode("no such account");
    }

    @Transactional(readOnly = true)
    public Optional<UserAccount> find(String id) {
        return users.findById(id);
    }

    @Transactional(readOnly = true)
    public UserAccount get(String id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("The user " + id));
    }

    @Transactional(readOnly = true)
    public Actor actor(String id) {
        UserAccount user = users.findById(id).filter(found -> ACTIVE.equals(found.status)).orElseThrow(() -> ApiException.unauthorized("The account is not active."));
        Set<String> permissions = new TreeSet<>();
        for (String role : user.roles) {
            roles.findById(role).ifPresent(found -> permissions.addAll(found.permissions));
        }
        return new Actor(user, permissions);
    }

    /** Checks a password for a sign-in or a signature. The result is stored, also when it is wrong. */
    @Transactional
    public SignIn verify(String id, String password, String ip, boolean signIn) {
        UserAccount user = users.findById(id).orElse(null);
        boolean match = encoder.matches(password, user == null || user.passwordHash == null ? unknown : user.passwordHash);
        boolean known = user != null && user.passwordHash != null;
        SignIn result = known && LOCKED.equals(user.status) ? SignIn.LOCKED : known && match && ACTIVE.equals(user.status) ? SignIn.OK : SignIn.WRONG;
        if (result == SignIn.OK) {
            user.failedAttempts = 0;
            if (signIn) {
                user.lastLoginAt = clock.instant();
                if (user.passwordChangedAt == null || user.passwordChangedAt.plus(Duration.ofDays(properties.passwordDays())).isBefore(clock.instant())) {
                    user.mustChangePassword = true;
                }
            }
        } else if (known && result == SignIn.WRONG && ACTIVE.equals(user.status)) {
            user.failedAttempts++;
            if (user.failedAttempts >= properties.lockAfter()) {
                user.status = LOCKED;
                user.tokenVersion++;
                audit.log(AuditService.SYSTEM, Event.of("User status changed", "", id).change(ACTIVE, LOCKED).why(user.failedAttempts + " failed passwords"));
                result = SignIn.LOCKED;
            }
        }
        if (user != null) {
            users.save(user);
        }
        if (signIn || result != SignIn.OK) {
            LoginEvent event = new LoginEvent();
            event.at = clock.instant();
            event.userId = id.length() > 80 ? id.substring(0, 80) : id;
            event.success = result == SignIn.OK;
            event.ip = ip;
            logins.save(event);
        }
        return result;
    }

    /** Confirms the password behind an electronic signature. */
    @Transactional
    public boolean confirm(Actor actor, String password, String ip) {
        return password != null && verify(actor.id(), password, ip, false) == SignIn.OK;
    }

    @Transactional
    public void changePassword(String id, String current, String next) {
        UserAccount user = get(id);
        if (user.passwordHash == null || !encoder.matches(current, user.passwordHash)) {
            throw ApiException.invalid("The current password is not correct.");
        }
        if (encoder.matches(next, user.passwordHash)) {
            throw ApiException.invalid("Choose a password that is different from the current one.");
        }
        setPassword(user, next, false);
        audit.log(id, Event.of("Password changed", "", id));
    }

    @Transactional
    public void resetPassword(Actor actor, String id, String next, String reason) {
        actor.require(MANAGE);
        UserAccount user = get(id);
        setPassword(user, next, true);
        if (LOCKED.equals(user.status)) {
            user.status = ACTIVE;
        }
        audit.log(actor.id(), Event.of("Password reset", "", id).why(reason));
    }

    public void setPassword(UserAccount user, String password, boolean temporary) {
        long kinds = List.of("[a-z]", "[A-Z]", "[0-9]", "[^A-Za-z0-9]").stream().filter(kind -> java.util.regex.Pattern.compile(kind).matcher(password).find()).count();
        if (password.length() < properties.passwordMinimum() || kinds < 3) {
            throw ApiException.invalid("Use at least " + properties.passwordMinimum() + " characters with three of these: small letters, capital letters, digits, special characters.");
        }
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > BCRYPT_BYTES) {
            throw ApiException.invalid("Keep the password to " + BCRYPT_BYTES + " characters.");
        }
        user.passwordHash = encoder.encode(password);
        user.passwordChangedAt = clock.instant();
        user.mustChangePassword = temporary;
        user.failedAttempts = 0;
        user.tokenVersion++;
        users.save(user);
    }

    @Transactional
    public void signOut(Actor actor) {
        UserAccount user = get(actor.id());
        user.tokenVersion++;
        users.save(user);
    }

    @Transactional(readOnly = true)
    public List<UserAccount> all() {
        return users.findAllByOrderByName();
    }

    @Transactional
    public UserAccount create(Actor actor, String id, Change change, String password) {
        actor.require(MANAGE);
        if (users.existsById(id)) {
            throw ApiException.conflict("The user ID " + id + " exists.");
        }
        UserAccount user = new UserAccount();
        user.id = id;
        user.status = ACTIVE;
        user.createdAt = clock.instant();
        apply(actor, user, change);
        if (password == null || password.isBlank()) {
            users.save(user);
        } else {
            setPassword(user, password, true);
        }
        audit.log(actor.id(), Event.of("User created", "", id).change("", String.join(", ", user.roles)).why(change.reason()));
        return user;
    }

    @Transactional
    public UserAccount update(Actor actor, String id, Change change, Integer version) {
        actor.require(MANAGE);
        UserAccount user = get(id);
        ApiException.checkVersion(version, user.version);
        String oldRoles = String.join(", ", user.roles);
        String oldName = user.name + ", " + user.employeeId + ", " + user.email;
        apply(actor, user, change);
        String newRoles = String.join(", ", user.roles);
        String newName = user.name + ", " + user.employeeId + ", " + user.email;
        if (!oldRoles.equals(newRoles)) {
            audit.log(actor.id(), Event.of("User roles changed", "", id).change(oldRoles, newRoles).why(change.reason()));
        }
        if (!oldName.equals(newName)) {
            audit.log(actor.id(), Event.of("User details changed", "", id).change(oldName, newName).why(change.reason()));
        }
        return users.save(user);
    }

    private void apply(Actor actor, UserAccount user, Change change) {
        for (String role : change.roles()) {
            Role found = roles.findById(role).orElseThrow(() -> ApiException.invalid("The role " + role + " does not exist."));
            boolean administrator = found.permissions.contains(MANAGE) || found.permissions.contains("admin.config");
            if (!user.roles.contains(role) && administrator && !actor.may("admin.config")) {
                throw ApiException.denied("The role " + role + " gives administrator rights. Assigning it needs the permission admin.config.");
            }
        }
        if (actor.id().equals(user.id) && !user.roles.equals(new TreeSet<>(change.roles()))) {
            throw ApiException.denied("You cannot change your own roles. Ask another administrator.");
        }
        user.name = change.name().strip();
        user.employeeId = change.employeeId() == null ? "" : change.employeeId().strip();
        user.email = change.email() == null ? "" : change.email().strip();
        user.roles = new TreeSet<>(change.roles());
    }

    @Transactional
    public UserAccount setStatus(Actor actor, String id, String status, String reason) {
        actor.require(MANAGE);
        if (!Set.of(ACTIVE, "Inactive").contains(status)) {
            throw ApiException.invalid("The status can be Active or Inactive.");
        }
        if (actor.id().equals(id)) {
            throw ApiException.denied("You cannot change the status of your own account.");
        }
        UserAccount user = get(id);
        audit.log(actor.id(), Event.of("User status changed", "", id).change(user.status, status).why(reason));
        user.status = status;
        user.failedAttempts = 0;
        user.tokenVersion++;
        return users.save(user);
    }

    @Transactional(readOnly = true)
    public List<LoginEvent> logins(Actor actor) {
        actor.require(MANAGE);
        return logins.findTop200ByOrderByAtDesc();
    }

    @Transactional(readOnly = true)
    public List<Role> roles() {
        return roles.findAllByOrderByName();
    }

    @Transactional
    public Role changeRole(Actor actor, String name, Set<String> permissions, String reason) {
        actor.require("admin.config");
        Role role = roles.findById(name).orElseThrow(() -> ApiException.notFound("The role " + name));
        if (!Permissions.ALL.keySet().containsAll(permissions)) {
            throw ApiException.invalid("The list has an unknown permission.");
        }
        if (actor.user().roles.contains(name)) {
            throw ApiException.denied("You cannot change a role that you hold.");
        }
        audit.log(actor.id(), Event.of("Role permissions changed", "", name).change(String.join(", ", role.permissions), String.join(", ", new TreeSet<>(permissions))).why(reason));
        role.permissions = new TreeSet<>(permissions);
        return roles.save(role);
    }
}
