package com.gxp.appstudio.web;

import com.gxp.appstudio.common.PageResult;
import com.gxp.appstudio.domain.AuditEntry;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.AuditService;
import com.gxp.appstudio.service.ReportService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Audit trail and reports. */
@RestController
@RequestMapping("/api/v1")
public class ComplianceController {

    private static final int EXPORT_LIMIT = 10_000;

    private final AuditService audit;
    private final ReportService reports;
    private final CurrentActor current;

    public ComplianceController(AuditService audit, ReportService reports, CurrentActor current) {
        this.audit = audit;
        this.reports = reports;
        this.current = current;
    }

    @GetMapping("/audit")
    public PageResult<AuditEntry> search(@RequestParam(name = "applicationId", defaultValue = "") String application, @RequestParam(name = "user", defaultValue = "") String user,
            @RequestParam(name = "action", defaultValue = "") String action, @RequestParam(name = "q", defaultValue = "") String text, @RequestParam(name = "from", required = false) LocalDate from,
            @RequestParam(name = "to", required = false) LocalDate to, @RequestParam(name = "page", defaultValue = "0") int page, @RequestParam(name = "size", defaultValue = "50") int size) {
        current.get().require("audit.view");
        return audit.search(application, user, action, text, from, to, Math.max(0, page), PageResult.size(size));
    }

    @GetMapping("/audit/actions")
    public List<String> actions() {
        current.get().require("audit.view");
        return audit.actions();
    }

    @PostMapping("/audit/verify")
    public AuditService.Check verify() {
        Actor actor = current.get();
        actor.require("audit.view");
        AuditService.Check check = audit.verify();
        audit.log(actor.id(), AuditService.Event.of("Audit trail verified", "", "").change("", check.valid() ? check.entries() + " entries are intact" : "The chain breaks at entry " + check.brokenAt()));
        return check;
    }

    @GetMapping("/audit/export")
    public ResponseEntity<byte[]> export(@RequestParam(name = "applicationId", defaultValue = "") String application, @RequestParam(name = "user", defaultValue = "") String user,
            @RequestParam(name = "action", defaultValue = "") String action, @RequestParam(name = "q", defaultValue = "") String text, @RequestParam(name = "from", required = false) LocalDate from,
            @RequestParam(name = "to", required = false) LocalDate to) {
        Actor actor = current.get();
        actor.require("audit.view");
        actor.require("export");
        PageResult<AuditEntry> found = audit.search(application, user, action, text, from, to, 0, EXPORT_LIMIT);
        if (found.total() > EXPORT_LIMIT) {
            throw com.gxp.appstudio.common.ApiException.invalid("The result has " + found.total() + " events. Narrow the filter to " + EXPORT_LIMIT + " or fewer.");
        }
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("No.", "Time (UTC)", "User", "Event", "Application", "Reference", "Field", "Old value", "New value", "Reason", "Hash"));
        found.items().forEach(item -> rows.add(List.of(item.seq.toString(), Instant.ofEpochMilli(item.atMs).toString(), item.userId, item.action, item.applicationId, item.reference, item.field, item.oldValue,
                item.newValue, item.reason, item.hash)));
        audit.log(actor.id(), AuditService.Event.of("Audit trail exported", application, "").change("", found.total() + " events"));
        return Csv.file("audit-trail.csv", rows);
    }

    @GetMapping("/reports/service-times")
    public List<ReportService.StepTime> serviceTimes() {
        return reports.serviceTimes(current.get());
    }

    @GetMapping("/reports/throughput")
    public List<ReportService.Month> throughput() {
        return reports.throughput(current.get());
    }
}
