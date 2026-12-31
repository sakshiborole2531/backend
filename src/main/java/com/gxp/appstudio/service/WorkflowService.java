package com.gxp.appstudio.service;

import com.gxp.appstudio.config.AppStudioProperties;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.AppRecordRepository;
import com.gxp.appstudio.domain.RecordHistory;
import com.gxp.appstudio.domain.RecordHistoryRepository;
import com.gxp.appstudio.domain.RecordTask;
import com.gxp.appstudio.domain.RecordTaskRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.engine.Flows;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Lookups;
import com.gxp.appstudio.engine.Rules;
import com.gxp.appstudio.engine.Schedule;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.engine.Workflow;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Moves records through their approval workflow and carries out what the workflow, rules and logic flows ask for. */
@Service
public class WorkflowService {

    static final String OPEN = "Open";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

    private final AppRecordRepository records;
    private final RecordTaskRepository tasks;
    private final RecordHistoryRepository history;
    private final ApplicationService applications;
    private final AccessPolicy policy;
    private final MasterDataService masters;
    private final NotificationService notifications;
    private final AuditService audit;
    private final AccessRequestService accessRequests;
    private final Clock clock;
    private final AppStudioProperties properties;

    public WorkflowService(AppRecordRepository records, RecordTaskRepository tasks, RecordHistoryRepository history, ApplicationService applications, AccessPolicy policy,
            MasterDataService masters, NotificationService notifications, AuditService audit, AccessRequestService accessRequests, Clock clock, AppStudioProperties properties) {
        this.records = records;
        this.tasks = tasks;
        this.history = history;
        this.applications = applications;
        this.policy = policy;
        this.masters = masters;
        this.notifications = notifications;
        this.audit = audit;
        this.accessRequests = accessRequests;
        this.clock = clock;
        this.properties = properties;
    }

    public void note(AppRecord record, String user, String action, String comment) {
        RecordHistory line = new RecordHistory();
        line.recordId = record.id;
        line.at = clock.instant();
        line.userId = user;
        line.action = action.length() > 1000 ? action.substring(0, 1000) : action;
        line.comment = comment == null ? "" : comment;
        history.save(line);
    }

    private String title(AppRecord record) {
        return applications.get(record.applicationId).name + " " + record.id;
    }

    public void start(AppRecord record, FormDefinition form, String user) {
        Lookups lookups = masters.lookups();
        boolean again = "Returned".equals(record.status);
        audit.log(user, Event.of(again ? "Resubmitted" : "Submitted", record.applicationId, record.id).change(record.status, "In progress"));
        note(record, user, again ? "Resubmitted after correction" : "Submitted", "");
        record.status = "In progress";
        if (record.submittedAt == null) {
            record.submittedAt = clock.instant();
        }
        Rules.Result rules = Rules.run(form, record.data, "submit", lookups);
        follow(record, rules);
        record.queue = Workflow.start(form, rules);
        advance(record, form);
    }

    /** Opens the next tasks, or closes the record when no step is left. */
    public void advance(AppRecord record, FormDefinition form) {
        Workflow.Advance next = Workflow.advance(record.queue, record.data, masters.lookups());
        record.queue = next.queue();
        for (Workflow.Event event : next.events()) {
            switch (event.kind()) {
                case BRANCH -> note(record, AuditService.SYSTEM, event.text(), "");
                case NOTE -> distribute(record, event);
                case CONNECTOR -> note(record, AuditService.SYSTEM, "Connector " + event.text() + " is not set up on the server, so nothing was sent", "");
            }
        }
        if (next.completed()) {
            complete(record, form);
        } else {
            next.tasks().forEach(task -> open(record, task));
        }
        scheduleStatus(record, form);
        record.updatedAt = clock.instant();
        records.save(record);
    }

    private void open(AppRecord record, Workflow.Task step) {
        RecordTask task = new RecordTask();
        task.recordId = record.id;
        task.revision = record.revision;
        task.stepId = step.stepId();
        task.name = step.name();
        task.actorType = step.actorType();
        task.actorValue = step.actorValue();
        task.meaning = step.meaning();
        task.signatureRequired = step.signature();
        task.justificationRequired = step.justification();
        task.escalateTo = step.escalateTo();
        task.createdAt = clock.instant();
        task.dueAt = task.createdAt.plus(Duration.ofHours(step.hours()));
        task.status = OPEN;
        if ("timer".equals(task.actorType)) {
            tasks.save(task);
            return;
        }
        List<UserAccount> people = policy.assignees(record, task);
        if (people.isEmpty() && !"role".equals(task.actorType) && !"user".equals(task.actorType)) {
            // Nobody fits, for example no department head yet: the step goes to a role that can act or reassign it.
            task.actorValue = "mf".equals(task.actorType) ? "Platform Admin" : "Department Head";
            task.actorType = "role";
            people = policy.assignees(record, task);
        }
        tasks.save(task);
        people.forEach(user -> notifications.send(user.id, "Approval alert", title(record) + " is awaiting your approval: " + task.name + ".", record.id));
    }

    private void distribute(AppRecord record, Workflow.Event event) {
        List<?> to = Values.list(event.step().get("to"));
        List<?> targets = to.isEmpty() ? List.of(Values.list(event.step().get("by"))) : to;
        int sent = 0;
        for (Object target : targets) {
            List<?> by = Values.list(target);
            if (by.isEmpty()) {
                continue;
            }
            RecordTask probe = new RecordTask();
            probe.actorType = Values.text(by.get(0));
            probe.actorValue = by.size() > 1 ? Values.text(by.get(1)) : "";
            for (UserAccount user : policy.assignees(record, probe)) {
                sent += notifications.send(user.id, "Workflow notice", title(record) + ": " + event.text(), record.id);
            }
        }
        if (sent == 0) {
            note(record, AuditService.SYSTEM, event.text() + ": no recipient was found, so nothing was sent", "");
        }
    }

    private void complete(AppRecord record, FormDefinition form) {
        record.status = "Approved";
        record.completedAt = clock.instant();
        if ("access".equals(form.config().get("hook"))) {
            accessRequests.carryOut(record);
        }
        Rules.Result rules = Rules.run(form, record.data, "approved", masters.lookups());
        if (form.setting("lock") || rules.lock) {
            record.locked = true;
            audit.log(AuditService.SYSTEM, Event.of("Record locked", record.applicationId, record.id));
        }
        follow(record, rules);
        audit.log(AuditService.SYSTEM, Event.of("Workflow completed", record.applicationId, record.id).change("In progress", "Approved"));
        note(record, AuditService.SYSTEM, "Workflow completed, record " + (record.locked ? "locked" : "closed"), "");
        notifications.send(record.createdBy, "Completion", title(record) + " is approved and closed.", record.id);
        for (Map<String, Object> flow : form.flows("approved")) {
            Flows.Result result = Flows.run(flow, form, record.id, record.data, masters.lookups(), others(record, form));
            applyFlow(record, form, flow, result);
        }
    }

    private void follow(AppRecord record, Rules.Result rules) {
        rules.notices.forEach(notice -> notifications.send(notice.to(), "Rule alert", title(record) + ": " + notice.message(), record.id));
        rules.connectors.forEach(name -> note(record, AuditService.SYSTEM, "Connector " + name + " is not set up on the server, so nothing was sent", ""));
    }

    /** Stores the values and sends the messages of a finished logic flow. New records are made by the caller. */
    public void applyFlow(AppRecord record, FormDefinition form, Map<String, Object> flow, Flows.Result result) {
        String name = Values.text(flow.get("n"));
        if (!result.set.isEmpty()) {
            Map<String, Object> data = new LinkedHashMap<>(record.data);
            result.set.forEach((key, value) -> {
                if (!Objects.equals(Values.audit(data.get(key)), Values.audit(value))) {
                    audit.log(AuditService.SYSTEM, Event.of("Value set by logic flow", record.applicationId, record.id).field(form.label(key)).change(data.get(key), value).why(name));
                }
                data.put(key, value);
            });
            record.data = data;
        }
        note(record, AuditService.SYSTEM, "Logic flow " + name + ": " + (result.stop == null ? "completed" : "stopped, " + result.stop), String.join(" ", result.warnings));
        result.notices.forEach(notice -> notifications.send(notice.to(), "Workflow notice", title(record) + ": " + notice.message(), record.id));
    }

    public Flows.Records others(AppRecord record, FormDefinition form) {
        return new Flows.Records() {
            @Override
            public String duplicate(Map<String, Object> values) {
                List<String> found = null;
                for (Map.Entry<String, Object> value : values.entrySet()) {
                    List<String> same = records.withValue(record.applicationId, record.formId, record.id, value.getKey(), Values.text(value.getValue()));
                    found = found == null ? same : found.stream().filter(same::contains).toList();
                }
                return found == null || found.isEmpty() ? null : found.getFirst();
            }

            @Override
            public List<Schedule.Slot> slots() {
                return records.findByApplicationIdAndFormId(record.applicationId, record.formId).stream().filter(other -> !List.of("Draft", "Rejected", "Withdrawn").contains(other.status))
                        .map(other -> Schedule.slot(form, other.id, other.data)).filter(Objects::nonNull).toList();
            }
        };
    }

    /** Shows the planning status of a schedule record in its own field. */
    public void scheduleStatus(AppRecord record, FormDefinition form) {
        if (form.schedule().get("start") == null || form.field("schedule_status").isEmpty()) {
            return;
        }
        String status = switch (record.status) {
            case "In progress" -> tasks.findByRecordIdAndStatusOrderById(record.id, OPEN).stream().anyMatch(task -> "Confirmed".equals(task.meaning)) ? "Published" : "Awaiting approval";
            case "Approved" -> "Completed";
            default -> record.status;
        };
        if (!status.equals(record.data.get("schedule_status"))) {
            Map<String, Object> data = new LinkedHashMap<>(record.data);
            data.put("schedule_status", status);
            record.data = data;
        }
    }

    /** Runs waiting steps that are due, escalates overdue steps and sends reminders. */
    @Transactional
    public void tick() {
        Instant now = clock.instant();
        for (RecordTask task : tasks.findByStatusOrderByDueAt(OPEN)) {
            boolean due = !task.dueAt.isAfter(now);
            if (!due && (task.remindedAt != null || "timer".equals(task.actorType) || task.dueAt.minus(Duration.ofHours(properties.remindHours())).isAfter(now))) {
                continue;
            }
            if (due && task.escalatedAt != null) {
                continue;
            }
            AppRecord record = records.findById(task.recordId).orElseThrow();
            if (due && "timer".equals(task.actorType)) {
                task.status = "Approved";
                task.decidedBy = AuditService.SYSTEM;
                task.decidedAt = now;
                tasks.save(task);
                advance(record, applications.form(record));
            } else if (due) {
                String to = task.escalateTo.isEmpty() ? properties.escalateTo() : task.escalateTo;
                task.escalatedAt = now;
                tasks.save(task);
                notifications.send(to, "Escalation", title(record) + " has passed its service time and was escalated to you.", record.id);
                audit.log(AuditService.SYSTEM, Event.of("SLA breach escalated", record.applicationId, record.id).field(task.name).change("", to));
                note(record, AuditService.SYSTEM, "Overdue, escalated to " + to, "");
            } else {
                task.remindedAt = now;
                tasks.save(task);
                String day = DAY.format(task.dueAt.atZone(ZoneId.of(properties.timeZone())));
                policy.assignees(record, task).forEach(user -> notifications.send(user.id, "Reminder", title(record) + " is due on " + day + ".", record.id));
            }
        }
    }
}
