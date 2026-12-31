package com.gxp.appstudio.web;

import com.gxp.appstudio.domain.LoginEvent;
import com.gxp.appstudio.domain.MasterItem;
import com.gxp.appstudio.domain.Role;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.MasterDataService;
import com.gxp.appstudio.service.Permissions;
import com.gxp.appstudio.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Users, roles and master data. */
@RestController
@RequestMapping("/api/v1")
public class AdminController {

    public record UserInput(@NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9._-]{1,79}", message = "Use small letters, digits, dot, dash and underscore.") String id, @NotBlank @Size(max = 160) String name,
            @Size(max = 40) String employeeId, @Email @Size(max = 200) String email, @NotEmpty Set<String> roles, @Size(max = 200) String password, Integer version,
            @NotBlank @Size(max = 1000) String reason) {

        UserService.Change change() {
            return new UserService.Change(name, employeeId, email, roles, reason);
        }
    }

    /** Never contains the password hash. */
    public record UserView(String id, String name, String employeeId, String email, String status, Set<String> roles, boolean hasPassword, boolean mustChangePassword, Instant lastLoginAt, Integer version) {
        static UserView of(UserAccount user) {
            return new UserView(user.id, user.name, user.employeeId, user.email, user.status, user.roles, user.passwordHash != null, user.mustChangePassword, user.lastLoginAt, user.version);
        }
    }

    public record Person(String id, String name, String role) {
    }

    public record Status(@NotBlank String status, @NotBlank @Size(max = 1000) String reason) {
    }

    public record Password(@NotBlank @Size(max = 200) String password, @NotBlank @Size(max = 1000) String reason) {
    }

    public record RoleInput(@NotNull Set<String> permissions, @NotBlank @Size(max = 1000) String reason) {
    }

    public record MasterInput(@NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String name, @Size(max = 40) String parentCode, @NotBlank String status, Map<String, Object> attributes,
            Integer version, @NotBlank @Size(max = 1000) String reason) {

        MasterDataService.Change change() {
            return new MasterDataService.Change(code, name, parentCode, status, attributes, version, reason);
        }
    }

    private final UserService users;
    private final MasterDataService masters;
    private final CurrentActor current;

    public AdminController(UserService users, MasterDataService masters, CurrentActor current) {
        this.users = users;
        this.masters = masters;
        this.current = current;
    }

    /** Names of active people, for example to choose a delegate. */
    @GetMapping("/people")
    public List<Person> people() {
        current.get();
        return users.all().stream().filter(user -> "Active".equals(user.status)).map(user -> new Person(user.id, user.name, user.roles.stream().findFirst().orElse(""))).toList();
    }

    @GetMapping("/users")
    public List<UserView> users() {
        Actor actor = current.get();
        actor.requireAny(UserService.MANAGE, "audit.view");
        return users.all().stream().map(UserView::of).toList();
    }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    public UserView createUser(@Valid @RequestBody UserInput input) {
        return UserView.of(users.create(current.get(), input.id(), input.change(), input.password()));
    }

    @PutMapping("/users/{id}")
    public UserView updateUser(@PathVariable("id") String id, @Valid @RequestBody UserInput input) {
        return UserView.of(users.update(current.get(), id, input.change(), input.version()));
    }

    /** Users are deactivated, never erased, because the audit trail refers to them. */
    @PostMapping("/users/{id}/status")
    public UserView userStatus(@PathVariable("id") String id, @Valid @RequestBody Status request) {
        return UserView.of(users.setStatus(current.get(), id, request.status(), request.reason()));
    }

    @PostMapping("/users/{id}/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resetPassword(@PathVariable("id") String id, @Valid @RequestBody Password request) {
        users.resetPassword(current.get(), id, request.password(), request.reason());
    }

    @GetMapping("/logins")
    public List<LoginEvent> logins() {
        return users.logins(current.get());
    }

    @GetMapping("/roles")
    public List<Role> roles() {
        current.get();
        return users.roles();
    }

    @GetMapping("/permissions")
    public Map<String, String> permissions() {
        current.get();
        return Permissions.ALL;
    }

    @PutMapping("/roles/{name}")
    public Role changeRole(@PathVariable("name") String name, @Valid @RequestBody RoleInput input) {
        return users.changeRole(current.get(), name, input.permissions(), input.reason());
    }

    @GetMapping("/masters")
    public Map<String, Long> masterTypes() {
        current.get();
        return masters.types();
    }

    @GetMapping("/masters/{type}")
    public List<MasterItem> master(@PathVariable("type") String type) {
        current.get();
        return masters.list(type);
    }

    @PostMapping("/masters/{type}")
    @ResponseStatus(HttpStatus.CREATED)
    public MasterItem createMaster(@PathVariable("type") String type, @Valid @RequestBody MasterInput input) {
        return masters.create(current.get(), type, input.change());
    }

    @PutMapping("/masters/items/{id}")
    public MasterItem updateMaster(@PathVariable("id") Long id, @Valid @RequestBody MasterInput input) {
        return masters.update(current.get(), id, input.change());
    }
}
