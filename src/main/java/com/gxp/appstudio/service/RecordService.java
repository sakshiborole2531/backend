package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.common.PageResult;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.AppRecordRepository;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.RecordHistory;
import com.gxp.appstudio.domain.RecordHistoryRepository;
import com.gxp.appstudio.domain.RecordTask;
import com.gxp.appstudio.domain.RecordTaskRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.engine.Flows;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.FormEngine;
import com.gxp.appstudio.engine.Hashes;
import com.gxp.appstudio.engine.Json;
import com.gxp.appstudio.engine.Lookups;
import com.gxp.appstudio.engine.Options;
import com.gxp.appstudio.engine.Rules;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates, changes and decides records. Every rule of the form and the workflow is applied here, not in the browser. */
@Service
public class RecordService {

    private static final String DRAFT = "Draft";
    private static final String RETURNED = "Returned";
    private static final String IN_PROGRESS = "In progress";
    private static final Pattern COUNTER = Pattern.compile("\\{(#+)\\}");
    private static final Map<String, String> SORT = Map.of("updated", "updated_at", "created", "created_at", "id", "id", "status", "status", "subject", "subject");

    /** What the form looks like for a person now. */
    public record FormView(Map<String, Object> data, Map<String, FormEngine.State> states, Map<String, List<String>> options, Map<String, String> errors) {
    }

    public record TaskView(Long id, String name, String waitingFor, String meaning, boolean signature, boolean justification, java.time.Instant dueAt, boolean overdue,
            boolean mine, String onBehalfOf, String status, String decidedBy, java.time.Instant decidedAt, String comment, int revision) {
    }

    public record Actions(boolean edit, boolean submit, boolean recall, boolean withdraw, boolean revise, boolean reassign) {
    }

    public record Detail(AppRecord record, String formName, boolean readOnly, Map<String, Object> layout, FormView form, List<TaskView> tasks, List<RecordHistory> history,
            List<SignatureService.View> signatures, Actions actions, String activeStep) {
    }

    public record Row(String id, String applicationId, String formId, String formName, String subject, String status, String department, String plant, String createdBy,
            java.time.Instant updatedAt, String waitingFor) {
    }

    private final AppRecordRepository records;
    private final RecordTaskRepository tasks;
    private final RecordHistoryRepository history;
    private final ApplicationService applications;
    private final AccessPolicy policy;
    private final WorkflowService workflow;
    private final MasterDataService masters;
    private final AuditService audit;
    private final SignatureService signatures;
    private final NotificationService notifications;
    private final UserService users;
    private final AttachmentService attachments;
    private final Clock clock;

    public RecordService(AppRecordRepository records, RecordTaskRepository tasks, RecordHistoryRepository history, ApplicationService applications, AccessPolicy policy, WorkflowService workflow,
            MasterDataService masters, AuditService audit, SignatureService signatures, NotificationService notifications, UserService users, AttachmentService attachments, Clock clock) {
        this.records = records;
        this.tasks = tasks;
        this.history = history;
        this.applications = applications;
        this.policy = policy;
        this.workflow = workflow;
        this.masters = masters;
        this.audit = audit;
        this.signatures = signatures;
        this.notifications = notifications;
        this.users = users;
        this.attachments = attachments;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reading

    @Transactional(readOnly = true)
    public PageResult<Row> search(Actor actor, String applicationId, String formId, String status, String text, int page, int size, String sort, boolean descending) {
        Application application = policy.open(actor, applicationId);
        PageRequest request = PageRequest.of(page, size, Sort.by(descending ? Sort.Direction.DESC : Sort.Direction.ASC, SORT.getOrDefault(sort, "updated_at")).and(Sort.by("id")));
        return PageResult.of(visible(actor, application, formId, status, text, waitingIds(actor), request), this::row);
    }

    /** Number of records a person may see. The IDs from waitingIds are passed in, so they are read once for many counts. */
    @Transactional(readOnly = true)
    public long count(Actor actor, Application application, String status, List<String> waiting) {
        return visible(actor, application, "*", status, "", waiting, PageRequest.of(0, 1, Sort.by("id"))).getTotalElements();
    }

    /** Records that wait for this person. The empty entry keeps the list valid for the query when there are none. */
    @Transactional(readOnly = true)
    public List<String> waitingIds(Actor actor) {
        List<String> waiting = new ArrayList<>(List.of(""));
        myTasks(actor).stream().map(item -> item.record().id).forEach(waiting::add);
        return waiting;
    }

    /** All records of a form a person may see. The limit protects the server; a larger result is refused, not cut. */
    @Transactional(readOnly = true)
    public List<AppRecord> all(Actor actor, Application application, String formId, String status, String text, int limit) {
        Page<AppRecord> found = visible(actor, application, formId, status, text, waitingIds(actor), PageRequest.of(0, limit, Sort.by("id")));
        if (found.getTotalElements() > limit) {
            throw ApiException.invalid("The result has " + found.getTotalElements() + " records. Narrow the filter to " + limit + " or fewer.");
        }
        return found.getContent();
    }

    private Page<AppRecord> visible(Actor actor, Application application, String formId, String status, String text, List<String> waiting, PageRequest request) {
        AccessPolicy.Scope scope = policy.scope(actor, application, "*".equals(formId) ? "" : formId);
        return records.search(application.id, formId, status, PageResult.like(text), scope.open() ? actor.id() : "", waiting, scope.seeAll(), scope.all(), scope.plantOnly(), scope.plant(),
                scope.departmentOnly(), scope.department(), request);
    }

    private Row row(AppRecord record) {
        String waiting = IN_PROGRESS.equals(record.status) ? String.join(", ", tasks.findByRecordIdAndStatusOrderById(record.id, WorkflowService.OPEN).stream().map(task -> waitingFor(record, task)).toList()) : "";
        return new Row(record.id, record.applicationId, record.formId, applications.form(record).name(), record.subject, record.status, record.department, record.plant, record.createdBy, record.updatedAt, waiting);
    }

    private String waitingFor(AppRecord record, RecordTask task) {
        if (task.assignedTo != null) {
            return users.find(task.assignedTo).map(user -> user.name).orElse(task.assignedTo);
        }
        return switch (task.actorType) {
            case "manager" -> "Reporting manager";
            case "dept" -> "Department Head, " + record.department;
            case "user" -> users.find(task.actorValue).map(user -> user.name).orElse(task.actorValue);
            case "timer" -> "Timer";
            default -> task.actorValue;
        };
    }

    @Transactional(readOnly = true)
    public AppRecord find(Actor actor, String id) {
        AppRecord record = records.findById(id).orElseThrow(() -> ApiException.notFound("The record " + id));
        if (!policy.canView(actor, record)) {
            throw ApiException.notFound("The record " + id);
        }
        return record;
    }

    @Transactional(readOnly = true)
    public Detail detail(Actor actor, String id) {
        AppRecord record = find(actor, id);
        Application application = applications.get(record.applicationId);
        FormDefinition form = applications.form(record);
        boolean open = "Released".equals(application.status) && !applications.readOnly(application);
        boolean owner = record.createdBy.equals(actor.id());
        List<TaskView> views = new ArrayList<>();
        String step = null;
        boolean mine = false;
        List<RecordTask> all = tasks.findByRecordIdOrderById(id);
        for (RecordTask task : all) {
            AccessPolicy.Mandate mandate = WorkflowService.OPEN.equals(task.status) && open ? policy.mandate(actor.user(), record, task).orElse(null) : null;
            if (mandate != null && step == null) {
                step = task.name;
            }
            mine |= mandate != null;
            views.add(new TaskView(task.id, task.name, waitingFor(record, task), task.meaning, task.signatureRequired && form.setting("esign"), task.justificationRequired, task.dueAt,
                    WorkflowService.OPEN.equals(task.status) && task.dueAt.isBefore(clock.instant()), mandate != null, mandate == null ? null : mandate.onBehalfOf(), task.status, task.decidedBy,
                    task.decidedAt, task.comment, task.revision));
        }
        boolean editable = open && owner && List.of(DRAFT, RETURNED).contains(record.status);
        boolean running = open && IN_PROGRESS.equals(record.status);
        Actions actions = new Actions(editable, editable, running && owner && form.setting("recall") && !decided(record, all), editable, open && owner && "Approved".equals(record.status),
                running && (mine || actor.may(UserService.MANAGE)));
        return new Detail(record, form.name(), !open, applications.layout(form), view(form, Json.copyMap(record.data), actor, editable ? null : step, !editable && step == null, false), views,
                history.findByRecordIdOrderById(id), signatures.of(id), actions, step);
    }

    private FormView view(FormDefinition form, Map<String, Object> data, Actor actor, String step, boolean viewOnly, boolean check) {
        Lookups lookups = masters.lookups();
        FormEngine engine = new FormEngine(form, lookups);
        Map<String, Object> shown = viewOnly ? Json.copyMap(data) : data;
        Map<String, FormEngine.State> states = engine.evaluate(shown, actor.roles(), step);
        Map<String, String> errors = check ? engine.validate(data, states) : Map.of();
        if (viewOnly) {
            states.replaceAll((key, state) -> new FormEngine.State(state.visible(), true, state.required(), state.locked()));
            shown = data;
        }
        Map<String, List<String>> options = new LinkedHashMap<>();
        for (Map<String, Object> field : form.inputs()) {
            String key = Values.text(field.get("k"));
            if (List.of("select", "radio", "multi").contains(FormDefinition.type(field))) {
                options.put(key, viewOnly || states.get(key).readOnly() ? Values.strings(shown.get(key)) : Options.of(field, shown, lookups).orElse(List.of()));
            }
            for (Map<String, Object> column : Values.maps(field.get("cols"))) {
                if (List.of("select", "master").contains(FormDefinition.type(column))) {
                    options.put(key + "." + column.get("k"), Options.of(column, Map.of(), lookups).orElse(List.of()));
                }
            }
        }
        Map<String, Object> visible = new LinkedHashMap<>(shown);
        states.forEach((key, state) -> {
            if (!state.visible() && hiddenByRole(form, key, actor)) {
                visible.remove(key);
            }
        });
        return new FormView(visible, states, options, errors);
    }

    /** Values that a role may not see are not sent at all. */
    private static boolean hiddenByRole(FormDefinition form, String key, Actor actor) {
        Map<String, Object> security = Values.map(form.field(key).orElse(Map.of()).get("sec"));
        return !security.isEmpty() && actor.roles().stream().allMatch(role -> "hide".equals(security.get(role)));
    }

    /** An empty form with its default values. */
    @Transactional(readOnly = true)
    public FormView blank(Actor actor, String applicationId, String formId) {
        Application application = policy.open(actor, applicationId);
        FormDefinition form = applications.form(application, formId);
        requireCreate(actor, application, form);
        return view(form, defaults(form, actor), actor, null, false, false);
    }

    private Map<String, Object> defaults(FormDefinition form, Actor actor) {
        Map<String, Object> employee = masters.employee(actor.user().employeeId);
        Map<String, Object> data = new LinkedHashMap<>();
        for (Map<String, Object> field : form.inputs()) {
            String key = Values.text(field.get("k"));
            Object value = field.get("def");
            if ("today".equals(value)) {
                value = LocalDate.now(clock).toString();
            }
            if (value == null && List.of("plant", "department").contains(key)) {
                value = employee.get(key);
            }
            if (!Values.blank(value)) {
                data.put(key, value);
            }
        }
        return data;
    }

    /** Recalculates a form while a person types. Nothing is stored. */
    @Transactional(readOnly = true)
    public FormView evaluate(Actor actor, String applicationId, String formId, String recordId, Map<String, Object> sent, boolean check) {
        if (recordId == null || recordId.isEmpty()) {
            Application application = policy.open(actor, applicationId);
            FormDefinition form = applications.form(application, formId);
            requireCreate(actor, application, form);
            return view(form, new FormEngine(form, masters.lookups()).merge(Map.of(), sent, actor.roles(), null), actor, null, false, check);
        }
        AppRecord record = find(actor, recordId);
        FormDefinition form = applications.form(record);
        String step = step(actor, record);
        return view(form, new FormEngine(form, masters.lookups()).merge(record.data, sent, actor.roles(), step), actor, step, false, check);
    }

    private String step(Actor actor, AppRecord record) {
        if (!IN_PROGRESS.equals(record.status)) {
            return null;
        }
        return tasks.findByRecordIdAndStatusOrderById(record.id, WorkflowService.OPEN).stream().filter(task -> policy.mandate(actor.user(), record, task).isPresent()).map(task -> task.name).findFirst()
                .orElseThrow(() -> ApiException.denied("This record does not wait for you."));
    }

    // ------------------------------------------------------------------ creating and changing

    private void requireCreate(Actor actor, Application application, FormDefinition form) {
        applications.requireOpen(application);
        if (!policy.canCreate(actor, application, form)) {
            throw ApiException.denied("You cannot create records with the form " + form.name() + ".");
        }
    }

    @Transactional
    public AppRecord create(Actor actor, String applicationId, String formId, Map<String, Object> sent) {
        Application application = policy.open(actor, applicationId);
        FormDefinition form = applications.form(application, formId);
        requireCreate(actor, application, form);
        return insert(actor.user(), application, form, new FormEngine(form, masters.lookups()).merge(Map.of(), sent, actor.roles(), null));
    }

    private AppRecord insert(UserAccount owner, Application application, FormDefinition form, Map<String, Object> data) {
        AppRecord record = new AppRecord();
        Map<String, Object> employee = masters.employee(owner.employeeId);
        Map<String, Object> auto = form.inputs().stream().filter(field -> "auto".equals(FormDefinition.type(field))).findFirst().orElse(null);
        String pattern = auto == null || Values.blank(auto.get("pat")) ? (form.formId().isEmpty() ? application.code : form.config().get("formCode")) + "-{YYYY}-{####}" : Values.text(auto.get("pat"));
        LocalDate today = LocalDate.now(clock);
        record.id = number(pattern, today, records.nextNumber(application.id, form.formId()));
        if (auto != null) {
            data.put(Values.text(auto.get("k")), record.id);
        }
        record.applicationId = application.id;
        record.formId = form.formId();
        record.versionNo = application.liveVersion;
        record.status = DRAFT;
        record.createdBy = owner.id;
        record.createdAt = clock.instant();
        record.updatedAt = record.createdAt;
        record.queue = List.of();
        record.data = data;
        describe(record, form, employee);
        workflow.scheduleStatus(record, form);
        records.save(record);
        attachments.claim(record, form, owner.id);
        audit.log(owner.id, Event.of("Record created", application.id, record.id).change("", DRAFT));
        for (Map<String, Object> field : form.inputs()) {
            Object value = record.data.get(field.get("k"));
            if (value != null && !"".equals(value)) {
                audit.log(owner.id, Event.of("Value entered", application.id, record.id).field(Values.text(field.get("l"))).change("", value));
            }
        }
        workflow.note(record, owner.id, "Created", "");
        return record;
    }

    static String number(String pattern, LocalDate today, long number) {
        String text = pattern.replace("{YYYY}", String.valueOf(today.getYear())).replace("{YY}", String.valueOf(today.getYear()).substring(2)).replace("{MM}", "%02d".formatted(today.getMonthValue()));
        Matcher counter = COUNTER.matcher(text);
        return counter.replaceFirst(match -> String.format("%0" + match.group(1).length() + "d", number));
    }

    private static void describe(AppRecord record, FormDefinition form, Map<String, Object> employee) {
        String subject = form.subject(record.data);
        record.subject = subject.length() > 300 ? subject.substring(0, 300) : subject;
        record.plant = Values.text(Values.blank(record.data.get("plant")) ? employee.get("plant") : record.data.get("plant"));
        record.department = Values.text(Values.blank(record.data.get("department")) ? employee.get("department") : record.data.get("department"));
    }

    private AppRecord owned(Actor actor, String id, Integer version) {
        AppRecord record = find(actor, id);
        applications.requireOpen(applications.get(record.applicationId));
        if (!record.createdBy.equals(actor.id())) {
            throw ApiException.denied("Only the initiator can change this record.");
        }
        ApiException.checkVersion(version, record.version);
        return record;
    }

    private static void require(AppRecord record, String... statuses) {
        if (!List.of(statuses).contains(record.status)) {
            throw ApiException.conflict("The record " + record.id + " is " + record.status.toLowerCase(java.util.Locale.ROOT) + ", so this is not possible.");
        }
    }

    @Transactional
    public AppRecord save(Actor actor, String id, Integer version, Map<String, Object> sent, String reason) {
        AppRecord record = owned(actor, id, version);
        require(record, DRAFT, RETURNED);
        FormDefinition form = applications.form(record);
        change(actor, record, form, new FormEngine(form, masters.lookups()).merge(record.data, sent, actor.roles(), null), reason, form.setting("reason") && !DRAFT.equals(record.status));
        return records.save(record);
    }

    private void change(Actor actor, AppRecord record, FormDefinition form, Map<String, Object> next, String reason, boolean reasonRequired) {
        List<Map<String, Object>> changed = form.inputs().stream().filter(field -> !same(record.data.get(field.get("k")), next.get(field.get("k")))).toList();
        if (changed.isEmpty()) {
            return;
        }
        if (reasonRequired && (reason == null || reason.isBlank())) {
            throw ApiException.invalid("Give a reason for the change.", Map.of("reason", "A reason is required."));
        }
        for (Map<String, Object> field : changed) {
            audit.log(actor.id(), Event.of("Value changed", record.applicationId, record.id).field(Values.text(field.get("l"))).change(record.data.get(field.get("k")), next.get(field.get("k"))).why(reason));
        }
        record.data = next;
        record.updatedAt = clock.instant();
        describe(record, form, Map.of("plant", record.plant, "department", record.department));
        attachments.claim(record, form, actor.id());
    }

    private static boolean same(Object one, Object two) {
        return Json.canonical(one == null ? "" : one).equals(Json.canonical(two == null ? "" : two));
    }

    @Transactional
    public AppRecord submit(Actor actor, String id, Integer version) {
        AppRecord record = owned(actor, id, version);
        require(record, DRAFT, RETURNED);
        FormDefinition form = applications.form(record);
        Lookups lookups = masters.lookups();
        Map<String, Object> data = Json.copyMap(record.data);
        FormEngine engine = new FormEngine(form, lookups);
        Map<String, FormEngine.State> states = engine.evaluate(data, actor.roles(), null);
        Map<String, String> errors = engine.validate(data, states);
        if (!errors.isEmpty()) {
            throw ApiException.invalid(errors.size() + (errors.size() == 1 ? " field needs" : " fields need") + " attention.", errors);
        }
        List<String> blocks = new ArrayList<>(Rules.run(form, data, "submit", lookups).block);
        blocks.addAll(Rules.run(form, data, "change", lookups).block);
        if (!blocks.isEmpty()) {
            throw ApiException.invalid(blocks.getFirst());
        }
        change(actor, record, form, data, "Calculated at submission", false);
        if (!form.schedule().isEmpty()) {
            records.lock("schedule " + record.applicationId);
        }
        List<Flows.NewRecord> follow = new ArrayList<>();
        for (Map<String, Object> flow : form.flows("submit")) {
            Flows.Result result = Flows.run(flow, form, record.id, record.data, lookups, workflow.others(record, form));
            if (result.stop != null) {
                throw ApiException.invalid(result.stop);
            }
            workflow.applyFlow(record, form, flow, result);
            follow.addAll(result.create);
        }
        workflow.start(record, form, actor.id());
        makeFollowUps(actor, record, follow);
        return record;
    }

    private void makeFollowUps(Actor actor, AppRecord source, List<Flows.NewRecord> wanted) {
        for (Flows.NewRecord item : wanted) {
            Application target = applications.get(item.applicationId());
            applications.requireOpen(target);
            FormDefinition form = applications.form(target, item.formId());
            Map<String, Object> data = Json.copyMap(item.data());
            new FormEngine(form, masters.lookups()).evaluate(data, List.of(), null);
            AppRecord made = insert(users.get(source.createdBy), target, form, data);
            workflow.note(made, AuditService.SYSTEM, "Created by logic flow from " + source.id, "");
            audit.log(AuditService.SYSTEM, Event.of("Record created by logic flow", target.id, made.id).why(source.id + ", started by " + actor.id()));
            if (!item.notifyRole().isEmpty()) {
                notifications.send(item.notifyRole(), "Workflow notice", "New draft " + made.id + " created from " + source.id, made.id);
            }
        }
    }

    /** Runs a logic flow that a person starts from an approved record, for example the weekly schedules of a monthly plan. */
    @Transactional
    public int runFlow(Actor actor, String id, String flowId) {
        AppRecord record = find(actor, id);
        applications.requireOpen(applications.get(record.applicationId));
        require(record, "Approved");
        FormDefinition form = applications.form(record);
        if (!policy.canCreate(actor, applications.get(record.applicationId), form)) {
            throw ApiException.denied("You cannot start this logic flow.");
        }
        Map<String, Object> flow = form.flows("button").stream().filter(item -> flowId.equals(item.get("id"))).findFirst().orElseThrow(() -> ApiException.notFound("The logic flow"));
        records.lock("flow " + id);
        String name = Values.text(flow.get("n"));
        if (history.findByRecordIdOrderById(id).stream().anyMatch(line -> line.action.equals("Logic flow " + name + ": completed"))) {
            throw ApiException.conflict("This logic flow has already run for " + id + ".");
        }
        Flows.Result result = Flows.run(flow, form, id, record.data, masters.lookups(), workflow.others(record, form));
        if (result.stop != null) {
            throw ApiException.invalid(result.stop);
        }
        workflow.applyFlow(record, form, flow, result);
        audit.log(actor.id(), Event.of("Logic flow started", record.applicationId, id).field(name));
        makeFollowUps(actor, record, result.create);
        records.save(record);
        return result.create.size();
    }

    @Transactional
    public AppRecord withdraw(Actor actor, String id, Integer version, String reason) {
        AppRecord record = owned(actor, id, version);
        require(record, DRAFT, RETURNED);
        audit.log(actor.id(), Event.of("Withdrawn", record.applicationId, id).change(record.status, "Withdrawn").why(reason));
        workflow.note(record, actor.id(), "Withdrawn", reason);
        record.status = "Withdrawn";
        record.locked = true;
        record.completedAt = clock.instant();
        record.updatedAt = record.completedAt;
        return records.save(record);
    }

    // ------------------------------------------------------------------ deciding

    public enum Decision {
        APPROVE("Approved"), RETURN("Returned"), REJECT("Rejected");

        final String status;

        Decision(String status) {
            this.status = status;
        }
    }

    /** Tells the caller whether this decision needs the password as an electronic signature. */
    @Transactional(readOnly = true)
    public boolean needsSignature(Actor actor, String id, Long taskId) {
        AppRecord record = find(actor, id);
        return task(record, taskId).signatureRequired && applications.form(record).setting("esign");
    }

    private RecordTask task(AppRecord record, Long taskId) {
        return tasks.findByRecordIdAndStatusOrderById(record.id, WorkflowService.OPEN).stream().filter(item -> item.id.equals(taskId)).findFirst()
                .orElseThrow(() -> ApiException.conflict("This step was already decided. Load the record again."));
    }

    /** @param signed true when the password was checked just before */
    @Transactional
    public AppRecord decide(Actor actor, String id, Long taskId, Integer version, Decision decision, String comment, Map<String, Object> sent, boolean signed) {
        AppRecord record = find(actor, id);
        applications.requireOpen(applications.get(record.applicationId));
        require(record, IN_PROGRESS);
        RecordTask task = task(record, taskId);
        AccessPolicy.Mandate mandate = policy.mandate(actor.user(), record, task).orElseThrow(() -> ApiException.denied("This step does not wait for you."));
        ApiException.checkVersion(version, record.version);
        FormDefinition form = applications.form(record);
        boolean signature = task.signatureRequired && form.setting("esign");
        if (signature && !signed) {
            throw ApiException.invalid("Sign with your password.", Map.of("password", "The password is required."));
        }
        String text = comment == null ? "" : comment.strip();
        if (text.isEmpty() && (decision != Decision.APPROVE || task.justificationRequired)) {
            throw ApiException.invalid("Give a comment.", Map.of("comment", task.justificationRequired ? "A justification is required." : "A comment to the initiator is required."));
        }
        if (decision == Decision.APPROVE) {
            completeStep(actor, record, form, task, sent == null ? Map.of() : sent);
        }
        String meaning = decision == Decision.APPROVE ? task.meaning : decision.status;
        if (signature) {
            signatures.sign(actor.user(), record.applicationId, record.id, String.valueOf(record.revision), meaning, dataHash(record), text);
        }
        String behalf = mandate.onBehalfOf() == null ? "" : " on behalf of " + users.get(mandate.onBehalfOf()).name;
        String result = switch (decision) {
            case APPROVE -> task.meaning;
            case RETURN -> "Returned for correction";
            case REJECT -> "Rejected";
        };
        audit.log(actor.id(), Event.of("Workflow decision", record.applicationId, record.id).field(task.name).change("Pending", result + behalf).why(text));
        workflow.note(record, actor.id(), task.name + ": " + result + behalf, text);
        task.status = decision.status;
        task.decidedBy = actor.id();
        task.onBehalfOf = mandate.onBehalfOf();
        task.decidedAt = clock.instant();
        task.comment = text;
        tasks.save(task);
        if (decision == Decision.APPROVE) {
            if (tasks.findByRecordIdAndStatusOrderById(id, WorkflowService.OPEN).isEmpty()) {
                workflow.advance(record, form);
            }
        } else {
            stop(record, form, decision);
        }
        record.updatedAt = clock.instant();
        return records.save(record);
    }

    static String dataHash(AppRecord record) {
        return Hashes.sha256(record.id + "|" + record.revision + "|" + Json.canonical(record.data));
    }

    private void completeStep(Actor actor, AppRecord record, FormDefinition form, RecordTask task, Map<String, Object> sent) {
        if (form.fields().stream().noneMatch(field -> task.name.equals(field.get("at")))) {
            return;
        }
        FormEngine engine = new FormEngine(form, masters.lookups());
        Map<String, Object> data = engine.merge(record.data, sent, actor.roles(), task.name);
        Map<String, String> errors = engine.validate(data, engine.evaluate(data, actor.roles(), task.name));
        if (!errors.isEmpty()) {
            throw ApiException.invalid("Complete " + errors.size() + (errors.size() == 1 ? " field" : " fields") + " for this step first.", errors);
        }
        change(actor, record, form, data, "Completed at " + task.name, false);
    }

    private void stop(AppRecord record, FormDefinition form, Decision decision) {
        cancelOpen(record);
        record.queue = List.of();
        record.status = decision.status;
        if (decision == Decision.RETURN) {
            record.revision++;
        } else {
            record.locked = true;
            record.completedAt = clock.instant();
        }
        workflow.scheduleStatus(record, form);
        notifications.send(record.createdBy, "Rejection", applications.get(record.applicationId).name + " " + record.id + " is now " + record.status + ".", record.id);
    }

    private void cancelOpen(AppRecord record) {
        for (RecordTask open : tasks.findByRecordIdAndStatusOrderById(record.id, WorkflowService.OPEN)) {
            open.status = "Cancelled";
            tasks.save(open);
        }
    }

    private static boolean decided(AppRecord record, List<RecordTask> all) {
        return all.stream().anyMatch(task -> task.revision == record.revision && task.decidedBy != null);
    }

    @Transactional
    public AppRecord recall(Actor actor, String id, Integer version, String reason) {
        AppRecord record = owned(actor, id, version);
        require(record, IN_PROGRESS);
        FormDefinition form = applications.form(record);
        if (!form.setting("recall") || decided(record, tasks.findByRecordIdOrderById(id))) {
            throw ApiException.conflict("A record can be recalled only until the first decision.");
        }
        cancelOpen(record);
        record.queue = List.of();
        record.status = RETURNED;
        record.revision++;
        record.updatedAt = clock.instant();
        workflow.scheduleStatus(record, form);
        workflow.note(record, actor.id(), "Recalled", reason);
        audit.log(actor.id(), Event.of("Recalled", record.applicationId, id).change(IN_PROGRESS, RETURNED).why(reason));
        return records.save(record);
    }

    @Transactional
    public AppRecord revise(Actor actor, String id, Integer version, String reason) {
        AppRecord record = owned(actor, id, version);
        require(record, "Approved");
        record.locked = false;
        record.revision++;
        record.status = RETURNED;
        record.completedAt = null;
        record.updatedAt = clock.instant();
        workflow.note(record, actor.id(), "New revision " + record.revision, reason);
        audit.log(actor.id(), Event.of("Revision created", record.applicationId, id).change(record.revision - 1, record.revision).why(reason));
        return records.save(record);
    }

    @Transactional
    public void reassign(Actor actor, String id, Long taskId, String to, String reason) {
        AppRecord record = find(actor, id);
        applications.requireOpen(applications.get(record.applicationId));
        require(record, IN_PROGRESS);
        RecordTask task = task(record, taskId);
        if (!actor.may(UserService.MANAGE) && policy.mandate(actor.user(), record, task).isEmpty()) {
            throw ApiException.denied("Only the person who has to act, or a user administrator, can reassign this step.");
        }
        UserAccount next = users.get(to);
        if (!"Active".equals(next.status) || next.id.equals(record.createdBy)) {
            throw ApiException.invalid("Choose an active user who is not the initiator.");
        }
        String before = waitingFor(record, task);
        task.assignedTo = next.id;
        if (!policy.canOpen(users.actor(next.id), applications.get(record.applicationId)) || policy.mandate(next, record, task).isEmpty()) {
            throw ApiException.invalid(next.name + " has no access to this application, so the step cannot go there.");
        }
        audit.log(actor.id(), Event.of("Task reassigned", record.applicationId, id).field(task.name).change(before, next.name).why(reason));
        tasks.save(task);
        workflow.note(record, actor.id(), "Reassigned to " + next.name, reason);
        notifications.send(next.id, "Approval alert", applications.get(record.applicationId).name + " " + id + " is awaiting your approval: " + task.name + ".", id);
    }

    // ------------------------------------------------------------------ inbox

    public record Waiting(AppRecord record, RecordTask task, String onBehalfOf) {
    }

    @Transactional(readOnly = true)
    public List<Waiting> myTasks(Actor actor) {
        List<Waiting> mine = new ArrayList<>();
        for (RecordTask task : tasks.findByStatusOrderByDueAt(WorkflowService.OPEN)) {
            AppRecord record = records.findById(task.recordId).orElseThrow();
            Application application = applications.get(record.applicationId);
            if ("Released".equals(application.status) && !applications.readOnly(application)) {
                policy.mandate(actor.user(), record, task).ifPresent(mandate -> mine.add(new Waiting(record, task, mandate.onBehalfOf())));
            }
        }
        return mine;
    }

    @Transactional(readOnly = true)
    public List<Waiting> decidedBy(Actor actor) {
        return tasks.findByDecidedByOrderByDecidedAtDesc(actor.id()).stream().limit(200).map(task -> new Waiting(records.findById(task.recordId).orElseThrow(), task, task.onBehalfOf)).toList();
    }
}
