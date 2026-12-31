package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.AccessGrant;
import com.gxp.appstudio.domain.AccessGrantRepository;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.ApplicationRepository;
import com.gxp.appstudio.domain.Delegation;
import com.gxp.appstudio.domain.DelegationRepository;
import com.gxp.appstudio.domain.RecordTask;
import com.gxp.appstudio.domain.RecordTaskRepository;
import com.gxp.appstudio.domain.Role;
import com.gxp.appstudio.domain.RoleRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.domain.UserAccountRepository;
import com.gxp.appstudio.engine.Expression;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Lookups;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** Who may see, create and approve what. The rules are those of the original application, decided on the server. */
@Service
public class AccessPolicy {

    public static final String VIEW = "view";
    public static final String CREATE = "create";
    public static final String APPROVE = "approve";
    public static final String EXPORT = "export";
    public static final Set<String> CAPABILITIES = Set.of(VIEW, CREATE, APPROVE, EXPORT, "design");
    /** Name of the main form in a grant for one form. */
    private static final String MAIN = "main";
    private static final String ACTIVE = "Active";
    private static final String DEPARTMENT_HEAD = "Department Head";
    private static final Pattern BUILDER = Pattern.compile("Developer|Designer");
    /** People with only these roles see their own records and the ones that wait for them. */
    private static final Set<String> OWN_RECORDS = Set.of("End User", "Project Team Member");
    private static final String TECHNICIAN = "Calibration Technician";

    /** @param onBehalfOf the person who delegated the task, or null */
    public record Mandate(String onBehalfOf) {
    }

    private final AccessGrantRepository grants;
    private final DelegationRepository delegations;
    private final RoleRepository roles;
    private final UserAccountRepository users;
    private final ApplicationRepository applications;
    private final RecordTaskRepository tasks;
    private final ApplicationService designs;
    private final MasterDataService masters;
    private final Clock clock;

    public AccessPolicy(AccessGrantRepository grants, DelegationRepository delegations, RoleRepository roles, UserAccountRepository users, ApplicationRepository applications,
            RecordTaskRepository tasks, ApplicationService designs, MasterDataService masters, Clock clock) {
        this.grants = grants;
        this.delegations = delegations;
        this.roles = roles;
        this.users = users;
        this.applications = applications;
        this.tasks = tasks;
        this.designs = designs;
        this.masters = masters;
        this.clock = clock;
    }

    private List<AccessGrant> valid(String user, String application) {
        LocalDate today = LocalDate.now(clock);
        return grants.findByUserIdAndStatus(user, ACTIVE).stream().filter(grant -> grant.applicationId.equals(application) && (grant.expiresOn == null || !grant.expiresOn.isBefore(today))).toList();
    }

    /** The grant that decides for one form: a block of the application, then the form, then the application. */
    private Optional<AccessGrant> grant(String user, String application, String formId) {
        List<AccessGrant> all = valid(user, application);
        Optional<AccessGrant> whole = all.stream().filter(grant -> grant.formId.isEmpty()).findFirst();
        if (whole.isPresent() && whole.get().blocked) {
            return whole;
        }
        String wanted = formId.isEmpty() ? MAIN : formId;
        return all.stream().filter(grant -> grant.formId.equals(wanted)).findFirst().or(() -> whole);
    }

    private static boolean gives(AccessGrant grant, String capability) {
        return !grant.blocked && List.of(grant.capabilities.split(",")).contains(capability);
    }

    private boolean byRole(UserAccount user, Application application) {
        return Values.strings(designs.live(application).get("access")).stream().anyMatch(user.roles::contains) || user.roles.stream().anyMatch(role -> BUILDER.matcher(role).find());
    }

    public boolean canOpen(Actor actor, Application application) {
        List<AccessGrant> all = valid(actor.id(), application.id);
        Optional<AccessGrant> whole = all.stream().filter(grant -> grant.formId.isEmpty()).findFirst();
        if (whole.isPresent() && whole.get().blocked) {
            return false;
        }
        if (all.stream().anyMatch(grant -> gives(grant, VIEW))) {
            return true;
        }
        return whole.isEmpty() && !application.grantOnly && byRole(actor.user(), application);
    }

    public Application open(Actor actor, String applicationId) {
        Application application = designs.get(applicationId);
        if (!canOpen(actor, application)) {
            throw ApiException.notFound("The application");
        }
        return application;
    }

    private boolean capability(UserAccount user, Application application, String formId, String capability) {
        return grant(user.id, application.id, formId).map(grant -> gives(grant, capability)).orElse(!application.grantOnly);
    }

    public boolean canCreate(Actor actor, Application application, FormDefinition form) {
        if (!"Released".equals(application.status) || designs.readOnly(application) || !canOpen(actor, application)) {
            return false;
        }
        Optional<AccessGrant> grant = grant(actor.id(), application.id, form.formId());
        if (grant.isPresent()) {
            return gives(grant.get(), CREATE);
        }
        return !application.grantOnly && actor.may("record.create") && (form.creatorRoles().isEmpty() || form.creatorRoles().stream().anyMatch(actor.user().roles::contains));
    }

    public boolean canExport(Actor actor, Application application) {
        return valid(actor.id(), application.id).isEmpty() ? !application.grantOnly && actor.may("export") : valid(actor.id(), application.id).stream().anyMatch(grant -> gives(grant, EXPORT));
    }

    /** Which records of a form a person sees beyond their own and the ones that wait for them. */
    public record Scope(boolean open, boolean seeAll, boolean all, boolean plantOnly, String plant, boolean departmentOnly, String department) {
        static final Scope NONE = new Scope(false, false, false, false, "", false, "");
    }

    public Scope scope(Actor actor, Application application, String formId) {
        Optional<AccessGrant> grant = grant(actor.id(), application.id, formId);
        if (grant.isPresent() && !gives(grant.get(), VIEW) || grant.isEmpty() && !application.grantOnly && !byRole(actor.user(), application)) {
            return Scope.NONE;
        }
        boolean seeAll = (grant.isPresent() || !application.grantOnly) && actor.may("record.view") && !ownRecordsOnly(actor, application);
        Map<String, Object> employee = masters.employee(actor.user().employeeId);
        List<String> scopes = actor.user().roles.stream().map(name -> roles.findById(name).map(role -> role.scope).orElse("all")).toList();
        return new Scope(true, seeAll, employee.isEmpty() || scopes.contains("all"), scopes.contains("plant"), Values.text(employee.get("plant")), scopes.contains("dept"), Values.text(employee.get("department")));
    }

    private boolean ownRecordsOnly(Actor actor, Application application) {
        // A calibration technician sees all calibration records, and in other applications only the own ones.
        boolean calibration = Values.truthy(designs.live(application).get("cal"));
        return actor.user().roles.stream().allMatch(role -> OWN_RECORDS.contains(role) || TECHNICIAN.equals(role) && !calibration);
    }

    public boolean canView(Actor actor, AppRecord record) {
        Scope scope = scope(actor, designs.get(record.applicationId), record.formId);
        if (!scope.open()) {
            return false;
        }
        if (record.createdBy.equals(actor.id())) {
            return true;
        }
        boolean within = scope.all() || scope.plantOnly() && (record.plant.isEmpty() || record.plant.equals(scope.plant()))
                || scope.departmentOnly() && (record.department.isEmpty() || record.department.equals(scope.department()));
        return scope.seeAll() && within || tasks.findByRecordIdAndStatusOrderById(record.id, "Open").stream().anyMatch(task -> mandate(actor.user(), record, task).isPresent());
    }

    /** The right to decide a task: directly or through a delegation. Never for a person's own record. */
    public Optional<Mandate> mandate(UserAccount user, AppRecord record, RecordTask task) {
        if (record.createdBy.equals(user.id) || !capability(user, designs.get(record.applicationId), record.formId, APPROVE)) {
            return Optional.empty();
        }
        if (direct(user, record, task)) {
            return Optional.of(new Mandate(null));
        }
        LocalDate today = LocalDate.now(clock);
        for (Delegation item : delegations.findByToUserAndEnded(user.id, false)) {
            if (item.startsOn.isAfter(today) || item.endsOn.isBefore(today) || !item.applicationId.isEmpty() && !item.applicationId.equals(record.applicationId) || item.fromUser.equals(record.createdBy)) {
                continue;
            }
            if (users.findById(item.fromUser).filter(from -> direct(from, record, task)).isPresent()) {
                return Optional.of(new Mandate(item.fromUser));
            }
        }
        return Optional.empty();
    }

    private boolean direct(UserAccount user, AppRecord record, RecordTask task) {
        if (!ACTIVE.equals(user.status) || "timer".equals(task.actorType)) {
            return false;
        }
        if (task.assignedTo != null) {
            return task.assignedTo.equals(user.id);
        }
        return switch (task.actorType) {
            case "user" -> user.id.equals(task.actorValue);
            case "manager" -> {
                String manager = users.findById(record.createdBy).map(creator -> Values.text(masters.employee(creator.employeeId).get("manager"))).orElse("");
                yield !manager.isEmpty() && manager.equals(user.employeeId);
            }
            case "dept" -> user.roles.contains(DEPARTMENT_HEAD) && Objects.equals(record.department, masters.employee(user.employeeId).get("department"));
            case "mf" -> named(record, task).filter(employee -> employee.equals(user.employeeId)).isPresent();
            case "role" -> user.roles.contains(task.actorValue) && inScope(user, task.actorValue, record);
            default -> false;
        };
    }

    /** Employee ID behind an actor such as "asset.sowner": the system owner of the asset in the record. */
    private Optional<String> named(AppRecord record, RecordTask task) {
        String[] path = task.actorValue.split("\\.", 2);
        Lookups lookups = masters.lookups();
        String wanted = Values.text(record.data.get(path[0]));
        return path.length < 2 || wanted.isEmpty() ? Optional.empty() : lookups.master(path[0]).stream()
                .filter(row -> wanted.equals(row.get("name")) || wanted.equals(row.get("code")) || wanted.equals(row.get("id"))).findFirst().map(row -> Expression.employeeId(row.get(path[1])));
    }

    private boolean inScope(UserAccount user, String roleName, AppRecord record) {
        String scope = roles.findById(roleName).map((Role role) -> role.scope).orElse("all");
        Map<String, Object> employee = masters.employee(user.employeeId);
        if ("all".equals(scope) || employee.isEmpty()) {
            return true;
        }
        return "plant".equals(scope) ? record.plant.isEmpty() || record.plant.equals(employee.get("plant")) : record.department.isEmpty() || record.department.equals(employee.get("department"));
    }

    public List<UserAccount> assignees(AppRecord record, RecordTask task) {
        return users.findByStatusOrderByName(ACTIVE).stream().filter(user -> !user.id.equals(record.createdBy) && direct(user, record, task)).toList();
    }

    public List<Application> openApplications(Actor actor) {
        return applications.findAllByOrderByName().stream().filter(application -> !"Retired".equals(application.status) && canOpen(actor, application)).toList();
    }
}
