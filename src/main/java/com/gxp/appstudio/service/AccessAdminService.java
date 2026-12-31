package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.AccessGrant;
import com.gxp.appstudio.domain.AccessGrantRepository;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.Delegation;
import com.gxp.appstudio.domain.DelegationRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Access of named people to applications, and delegation of approvals. */
@Service
public class AccessAdminService {

    private static final String ACTIVE = "Active";

    private final AccessGrantRepository grants;
    private final DelegationRepository delegations;
    private final ApplicationService applications;
    private final UserService users;
    private final NotificationService notifications;
    private final AuditService audit;
    private final Clock clock;

    public AccessAdminService(AccessGrantRepository grants, DelegationRepository delegations, ApplicationService applications, UserService users, NotificationService notifications, AuditService audit, Clock clock) {
        this.grants = grants;
        this.delegations = delegations;
        this.applications = applications;
        this.users = users;
        this.notifications = notifications;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<AccessGrant> grants(Actor actor, String applicationId) {
        actor.require(UserService.MANAGE);
        return grants.findByApplicationIdOrderByGrantedAtDesc(applicationId);
    }

    /** Gives a person access, or blocks them. An active grant for the same form is replaced. */
    @Transactional
    public AccessGrant grant(Actor actor, String applicationId, String userId, String formId, Set<String> capabilities, boolean blocked, LocalDate expires, String reason) {
        actor.require(UserService.MANAGE);
        if (actor.id().equals(userId)) {
            throw ApiException.denied("You cannot change your own access.");
        }
        Application application = applications.get(applicationId);
        UserAccount user = users.get(userId);
        if (!formId.isEmpty() && !"main".equals(formId)) {
            applications.form(application, formId);
        }
        if (!AccessPolicy.CAPABILITIES.containsAll(capabilities) || !blocked && capabilities.isEmpty()) {
            throw ApiException.invalid("Choose at least one of view, create, approve, export and design.");
        }
        if (expires != null && expires.isBefore(LocalDate.now(clock))) {
            throw ApiException.invalid("The end date is in the past.");
        }
        for (AccessGrant old : grants.findByUserIdAndStatus(userId, ACTIVE)) {
            if (old.applicationId.equals(applicationId) && old.formId.equals(formId)) {
                old.status = "Revoked";
                grants.saveAndFlush(old);
            }
        }
        AccessGrant item = new AccessGrant();
        item.userId = userId;
        item.applicationId = applicationId;
        item.formId = formId;
        item.capabilities = blocked ? "" : String.join(",", new TreeSet<>(capabilities));
        item.blocked = blocked;
        item.expiresOn = expires;
        item.reason = reason;
        item.grantedBy = actor.id();
        item.grantedAt = clock.instant();
        item.status = ACTIVE;
        audit.log(actor.id(), Event.of(blocked ? "Application access blocked" : "Application access granted", applicationId, userId).field(application.name + (formId.isEmpty() ? "" : " / " + formId))
                .change("", item.capabilities + (expires == null ? "" : " until " + expires)).why(reason));
        notifications.send(user.id, "Workflow notice", "Your access to " + application.name + " was changed.", "");
        return grants.save(item);
    }

    @Transactional
    public void revoke(Actor actor, Long id, String reason) {
        actor.require(UserService.MANAGE);
        AccessGrant item = grants.findById(id).filter(found -> ACTIVE.equals(found.status)).orElseThrow(() -> ApiException.notFound("The access entry"));
        if (item.userId.equals(actor.id())) {
            throw ApiException.denied("You cannot change your own access.");
        }
        item.status = "Revoked";
        grants.save(item);
        audit.log(actor.id(), Event.of("Application access revoked", item.applicationId, item.userId).change(item.blocked ? "blocked" : item.capabilities, "Revoked").why(reason));
    }

    @Transactional
    public void expireGrants() {
        LocalDate today = LocalDate.now(clock);
        for (AccessGrant item : grants.findByStatus(ACTIVE)) {
            if (item.expiresOn != null && item.expiresOn.isBefore(today)) {
                item.status = "Expired";
                grants.save(item);
                audit.log(AuditService.SYSTEM, Event.of("Application access expired", item.applicationId, item.userId).change(ACTIVE, "Expired"));
            }
        }
    }

    @Transactional(readOnly = true)
    public List<Delegation> delegations(Actor actor) {
        return Stream.concat(delegations.findByFromUserOrderByStartsOnDesc(actor.id()).stream(), delegations.findByToUserOrderByStartsOnDesc(actor.id()).stream()).toList();
    }

    @Transactional
    public Delegation delegate(Actor actor, String to, String applicationId, LocalDate from, LocalDate until, String reason) {
        UserAccount next = users.get(to);
        if (!ACTIVE.equals(next.status) || next.id.equals(actor.id())) {
            throw ApiException.invalid("Choose another active user.");
        }
        if (until.isBefore(from) || until.isBefore(LocalDate.now(clock))) {
            throw ApiException.invalid("The end date must not be before the start date or today.");
        }
        if (!applicationId.isEmpty()) {
            applications.get(applicationId);
        }
        Delegation item = new Delegation();
        item.fromUser = actor.id();
        item.toUser = to;
        item.applicationId = applicationId;
        item.startsOn = from;
        item.endsOn = until;
        item.reason = reason;
        audit.log(actor.id(), Event.of("Delegation created", applicationId, actor.id()).change("", next.name + ", " + from + " to " + until).why(reason));
        notifications.send(to, "Workflow notice", actor.user().name + " delegated approvals to you from " + from + " to " + until + ".", "");
        return delegations.save(item);
    }

    @Transactional
    public void endDelegation(Actor actor, Long id) {
        Delegation item = delegations.findById(id).filter(found -> found.fromUser.equals(actor.id()) && !found.ended).orElseThrow(() -> ApiException.notFound("The delegation"));
        item.ended = true;
        delegations.save(item);
        audit.log(actor.id(), Event.of("Delegation ended", item.applicationId, actor.id()).change(item.toUser, "Ended"));
    }
}
