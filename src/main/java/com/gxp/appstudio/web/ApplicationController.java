package com.gxp.appstudio.web;

import com.gxp.appstudio.domain.AccessGrant;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.Delegation;
import com.gxp.appstudio.domain.Notification;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.AccessAdminService;
import com.gxp.appstudio.service.AccessPolicy;
import com.gxp.appstudio.service.ApplicationService;
import com.gxp.appstudio.service.NotificationService;
import com.gxp.appstudio.service.ReportService;
import com.gxp.appstudio.service.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Live applications, access of named people, delegation and messages. */
@RestController
@RequestMapping("/api/v1")
public class ApplicationController {

    public record Form(Map<String, Object> layout, boolean canCreate) {
    }

    public record Detail(Application application, boolean readOnly, boolean canOpen, boolean canExport, List<Form> forms, List<Version> versions) {
    }

    public record Version(String version, String notes, String publishedBy, Instant publishedAt, String hash) {
    }

    public record Status(@NotBlank String status, @NotBlank @Size(max = 1000) String reason) {
    }

    public record GrantInput(@NotBlank String userId, String formId, @NotNull Set<String> capabilities, boolean blocked, LocalDate expiresOn, @NotBlank @Size(max = 1000) String reason) {
    }

    public record DelegationInput(@NotBlank String to, String applicationId, @NotNull LocalDate from, @NotNull LocalDate until, @NotBlank @Size(max = 1000) String reason) {
    }

    public record ReasonOnly(@NotBlank @Size(max = 1000) String reason) {
    }

    private final ApplicationService applications;
    private final AccessPolicy policy;
    private final AccessAdminService access;
    private final NotificationService notifications;
    private final ReportService reports;
    private final CurrentActor current;

    public ApplicationController(ApplicationService applications, AccessPolicy policy, AccessAdminService access, NotificationService notifications, ReportService reports, CurrentActor current) {
        this.applications = applications;
        this.policy = policy;
        this.access = access;
        this.notifications = notifications;
        this.reports = reports;
        this.current = current;
    }

    @GetMapping("/applications")
    public List<ReportService.Usage> list() {
        return reports.usage(current.get());
    }

    @GetMapping("/applications/{id}")
    public Detail detail(@PathVariable("id") String id) {
        Actor actor = current.get();
        // An administrator can see the application itself, for example to give access to it, but not its records.
        boolean administrator = actor.may(UserService.MANAGE) || actor.may("admin.config");
        Application application = administrator ? applications.get(id) : policy.open(actor, id);
        List<Form> forms = applications.forms(application).stream().filter(form -> administrator || policy.scope(actor, application, form.formId()).open())
                .map(form -> new Form(applications.layout(form), policy.canCreate(actor, application, form))).toList();
        List<Version> versions = applications.versions(id).stream().map(item -> new Version(item.versionNo, item.notes, item.publishedBy, item.publishedAt, item.configHash)).toList();
        return new Detail(application, applications.readOnly(application), policy.canOpen(actor, application), policy.canExport(actor, application), forms, versions);
    }

    @PostMapping("/applications/{id}/status")
    public Application status(@PathVariable("id") String id, @Valid @RequestBody Status request) {
        return applications.setStatus(current.get(), id, request.status(), request.reason());
    }

    @GetMapping("/applications/{id}/grants")
    public List<AccessGrant> grants(@PathVariable("id") String id) {
        return access.grants(current.get(), id);
    }

    @PostMapping("/applications/{id}/grants")
    @ResponseStatus(HttpStatus.CREATED)
    public AccessGrant grant(@PathVariable("id") String id, @Valid @RequestBody GrantInput input) {
        return access.grant(current.get(), id, input.userId(), input.formId() == null ? "" : input.formId(), input.capabilities(), input.blocked(), input.expiresOn(), input.reason());
    }

    @PostMapping("/grants/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable("id") Long id, @Valid @RequestBody ReasonOnly request) {
        access.revoke(current.get(), id, request.reason());
    }

    @GetMapping("/delegations")
    public List<Delegation> delegations() {
        return access.delegations(current.get());
    }

    @PostMapping("/delegations")
    @ResponseStatus(HttpStatus.CREATED)
    public Delegation delegate(@Valid @RequestBody DelegationInput input) {
        return access.delegate(current.get(), input.to(), input.applicationId() == null ? "" : input.applicationId(), input.from(), input.until(), input.reason());
    }

    @PostMapping("/delegations/{id}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void endDelegation(@PathVariable("id") Long id) {
        access.endDelegation(current.get(), id);
    }

    @GetMapping("/notifications")
    public Map<String, Object> notifications() {
        String user = current.get().id();
        List<Notification> items = notifications.of(user);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unread", notifications.unread(user));
        result.put("items", items);
        return result;
    }

    @PostMapping("/notifications/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read() {
        notifications.markAllRead(current.get().id());
    }
}
