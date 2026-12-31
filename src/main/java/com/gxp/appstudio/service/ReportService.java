package com.gxp.appstudio.service;

import com.gxp.appstudio.config.AppStudioProperties;
import com.gxp.appstudio.domain.AppRecordRepository;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.RecordTaskRepository;
import com.gxp.appstudio.security.Actor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Figures for the dashboard and the reports. Only applications whose records a person may see are counted. */
@Service
public class ReportService {

    public record Usage(String applicationId, String name, String version, String status, long records, long inProgress, boolean canCreate, boolean readOnly, String description, boolean canOpen) {
    }

    public record StepTime(String application, String step, long decided, double averageHours, long decidedLate, long open, long openOverdue) {
    }

    public record Month(String application, String month, long submitted, long approved) {
    }

    private final AppRecordRepository records;
    private final RecordTaskRepository tasks;
    private final RecordService recordService;
    private final ApplicationService applications;
    private final AccessPolicy policy;
    private final AppStudioProperties properties;

    public ReportService(AppRecordRepository records, RecordTaskRepository tasks, RecordService recordService, ApplicationService applications, AccessPolicy policy, AppStudioProperties properties) {
        this.records = records;
        this.tasks = tasks;
        this.recordService = recordService;
        this.applications = applications;
        this.policy = policy;
        this.properties = properties;
    }

    /** Administrators also get the applications they cannot open, without figures, so that they can manage the access to them. */
    @Transactional(readOnly = true)
    public List<Usage> usage(Actor actor) {
        List<Usage> usage = new ArrayList<>();
        List<String> waiting = recordService.waitingIds(actor);
        for (Application item : policy.openApplications(actor)) {
            boolean canCreate = applications.forms(item).stream().anyMatch(form -> policy.canCreate(actor, item, form));
            usage.add(new Usage(item.id, item.name, item.liveVersion, item.status, recordService.count(actor, item, "", waiting),
                    recordService.count(actor, item, "In progress", waiting), canCreate, applications.readOnly(item), item.description, true));
        }
        if (actor.may(UserService.MANAGE) || actor.may("admin.config")) {
            applications.all().stream().filter(item -> !policy.canOpen(actor, item)).forEach(item -> usage.add(new Usage(item.id, item.name, item.liveVersion, item.status, 0, 0, false,
                    applications.readOnly(item), item.description, false)));
        }
        return usage;
    }

    private Map<String, Application> reportable(Actor actor) {
        actor.requireAny("export", "audit.view");
        return policy.openApplications(actor).stream().filter(item -> {
            AccessPolicy.Scope scope = policy.scope(actor, item, "");
            return scope.seeAll() && scope.all();
        }).collect(Collectors.toMap(item -> item.id, Function.identity()));
    }

    @Transactional(readOnly = true)
    public List<StepTime> serviceTimes(Actor actor) {
        Map<String, Application> open = reportable(actor);
        return tasks.serviceTimes().stream().filter(row -> open.containsKey(row[0].toString()))
                .map(row -> new StepTime(open.get(row[0].toString()).name, (String) row[1], number(row[2]).longValue(), Math.round(number(row[3]).doubleValue() * 10) / 10.0, number(row[4]).longValue(),
                        number(row[6]).longValue(), number(row[5]).longValue())).toList();
    }

    @Transactional(readOnly = true)
    public List<Month> throughput(Actor actor) {
        Map<String, Application> open = reportable(actor);
        return records.throughput(properties.timeZone()).stream().filter(row -> open.containsKey(row[0].toString()))
                .map(row -> new Month(open.get(row[0].toString()).name, (String) row[1], number(row[2]).longValue(), number(row[3]).longValue())).toList();
    }

    private static Number number(Object value) {
        return value == null ? 0 : (Number) value;
    }
}
