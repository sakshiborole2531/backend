package com.gxp.appstudio.web;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.common.PageResult;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.Attachment;
import com.gxp.appstudio.domain.AuditEntry;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.AccessPolicy;
import com.gxp.appstudio.service.ApplicationService;
import com.gxp.appstudio.service.AttachmentService;
import com.gxp.appstudio.service.AuditService;
import com.gxp.appstudio.service.RecordService;
import com.gxp.appstudio.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Records of all applications: create, read, change, submit and decide. */
@RestController
@RequestMapping("/api/v1")
public class RecordController {

    private static final int EXPORT_LIMIT = 5000;

    public record Create(@NotBlank String applicationId, String formId, @NotNull Map<String, Object> data) {
    }

    public record Evaluate(@NotBlank String applicationId, String formId, String recordId, @NotNull Map<String, Object> data, boolean check) {
    }

    public record Save(@NotNull Map<String, Object> data, @NotNull Integer version, @Size(max = 1000) String reason) {
    }

    public record Version(@NotNull Integer version) {
    }

    public record Reason(@NotNull Integer version, @NotBlank @Size(max = 1000) String reason) {
    }

    public record Decide(@NotNull Long taskId, @NotNull Integer version, @NotNull RecordService.Decision decision, @Size(max = 4000) String comment, @Size(max = 200) String password,
            Map<String, Object> data) {
    }

    public record Reassign(@NotNull Long taskId, @NotBlank String to, @NotBlank @Size(max = 1000) String reason) {
    }

    public record Saved(String id, String status, Integer version) {
        static Saved of(AppRecord record) {
            return new Saved(record.id, record.status, record.version);
        }
    }

    public record Task(String recordId, String application, String subject, String step, String createdBy, java.time.Instant dueAt, String status, String onBehalfOf, java.time.Instant decidedAt) {
    }

    private final RecordService records;
    private final ApplicationService applications;
    private final AccessPolicy policy;
    private final AttachmentService attachments;
    private final AuditService audit;
    private final UserService users;
    private final CurrentActor current;

    public RecordController(RecordService records, ApplicationService applications, AccessPolicy policy, AttachmentService attachments, AuditService audit, UserService users, CurrentActor current) {
        this.records = records;
        this.applications = applications;
        this.policy = policy;
        this.attachments = attachments;
        this.audit = audit;
        this.users = users;
        this.current = current;
    }

    private static String form(String formId) {
        return formId == null ? "" : formId;
    }

    @GetMapping("/records")
    public PageResult<RecordService.Row> search(@RequestParam("applicationId") String applicationId, @RequestParam(name = "formId", defaultValue = "*") String formId,
            @RequestParam(name = "status", defaultValue = "") String status, @RequestParam(name = "q", defaultValue = "") String text, @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "25") int size, @RequestParam(name = "sort", defaultValue = "updated") String sort,
            @RequestParam(name = "descending", defaultValue = "true") boolean descending) {
        return records.search(current.get(), applicationId, formId, status, text, Math.max(0, page), PageResult.size(size), sort, descending);
    }

    @GetMapping("/records/blank")
    public RecordService.FormView blank(@RequestParam("applicationId") String applicationId, @RequestParam(name = "formId", defaultValue = "") String formId) {
        return records.blank(current.get(), applicationId, formId);
    }

    @PostMapping("/records/evaluate")
    public RecordService.FormView evaluate(@Valid @RequestBody Evaluate request) {
        return records.evaluate(current.get(), request.applicationId(), form(request.formId()), request.recordId(), request.data(), request.check());
    }

    @GetMapping("/records/{id}")
    public RecordService.Detail detail(@PathVariable("id") String id) {
        return records.detail(current.get(), id);
    }

    @GetMapping("/records/{id}/audit")
    public List<AuditEntry> history(@PathVariable("id") String id) {
        Actor actor = current.get();
        records.find(actor, id);
        actor.require("audit.view");
        return audit.of(id);
    }

    @PostMapping("/records")
    @ResponseStatus(HttpStatus.CREATED)
    public Saved create(@Valid @RequestBody Create request) {
        return Saved.of(records.create(current.get(), request.applicationId(), form(request.formId()), request.data()));
    }

    @PutMapping("/records/{id}")
    public Saved save(@PathVariable("id") String id, @Valid @RequestBody Save request) {
        return Saved.of(records.save(current.get(), id, request.version(), request.data(), request.reason()));
    }

    @PostMapping("/records/{id}/submit")
    public Saved submit(@PathVariable("id") String id, @Valid @RequestBody Version request) {
        return Saved.of(records.submit(current.get(), id, request.version()));
    }

    @PostMapping("/records/{id}/decision")
    public Saved decide(@PathVariable("id") String id, @Valid @RequestBody Decide request, HttpServletRequest http) {
        Actor actor = current.get();
        boolean signed = false;
        if (records.needsSignature(actor, id, request.taskId())) {
            signed = users.confirm(actor, request.password(), http.getRemoteAddr());
            if (!signed) {
                throw ApiException.invalid("The signature was not accepted.", Map.of("password", "The password is not correct."));
            }
        }
        return Saved.of(records.decide(actor, id, request.taskId(), request.version(), request.decision(), request.comment(), request.data(), signed));
    }

    @PostMapping("/records/{id}/recall")
    public Saved recall(@PathVariable("id") String id, @Valid @RequestBody Reason request) {
        return Saved.of(records.recall(current.get(), id, request.version(), request.reason()));
    }

    @PostMapping("/records/{id}/withdraw")
    public Saved withdraw(@PathVariable("id") String id, @Valid @RequestBody Reason request) {
        return Saved.of(records.withdraw(current.get(), id, request.version(), request.reason()));
    }

    @PostMapping("/records/{id}/revision")
    public Saved revise(@PathVariable("id") String id, @Valid @RequestBody Reason request) {
        return Saved.of(records.revise(current.get(), id, request.version(), request.reason()));
    }

    @PostMapping("/records/{id}/reassign")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reassign(@PathVariable("id") String id, @Valid @RequestBody Reassign request) {
        records.reassign(current.get(), id, request.taskId(), request.to(), request.reason());
    }

    @PostMapping("/records/{id}/flows/{flowId}")
    public Map<String, Integer> runFlow(@PathVariable("id") String id, @PathVariable("flowId") String flowId) {
        return Map.of("created", records.runFlow(current.get(), id, flowId));
    }

    @GetMapping("/records/export")
    public ResponseEntity<byte[]> export(@RequestParam("applicationId") String applicationId, @RequestParam(name = "formId", defaultValue = "") String formId,
            @RequestParam(name = "status", defaultValue = "") String status, @RequestParam(name = "q", defaultValue = "") String text) {
        Actor actor = current.get();
        Application application = policy.open(actor, applicationId);
        if (!policy.canExport(actor, application)) {
            throw ApiException.denied("You cannot export records of " + application.name + ".");
        }
        FormDefinition form = applications.form(application, formId);
        List<String> keys = form.inputs().stream().filter(field -> field.get("sec") == null).map(field -> Values.text(field.get("k"))).toList();
        List<List<String>> rows = new ArrayList<>();
        List<String> head = new ArrayList<>(List.of("Record", "Status", "Initiator", "Created", "Updated"));
        keys.forEach(key -> head.add(form.label(key)));
        rows.add(head);
        for (AppRecord record : records.all(actor, application, formId, status, text, EXPORT_LIMIT)) {
            List<String> row = new ArrayList<>(List.of(record.id, record.status, record.createdBy, record.createdAt.toString(), record.updatedAt.toString()));
            keys.forEach(key -> row.add(Values.audit(record.data.get(key))));
            rows.add(row);
        }
        audit.log(actor.id(), AuditService.Event.of("Records exported", application.id, application.name).change("", (rows.size() - 1) + " records"));
        return Csv.file(application.code + "-records.csv", rows);
    }

    @GetMapping("/tasks")
    public List<Task> tasks(@RequestParam(name = "view", defaultValue = "pending") String view) {
        Actor actor = current.get();
        List<RecordService.Waiting> found = "decided".equals(view) ? records.decidedBy(actor) : records.myTasks(actor);
        return found.stream().map(item -> new Task(item.record().id, applications.get(item.record().applicationId).name, item.record().subject, item.task().name, item.record().createdBy,
                item.task().dueAt, item.task().status, item.onBehalfOf(), item.task().decidedAt)).toList();
    }

    @PostMapping("/attachments")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> upload(@RequestParam("file") MultipartFile file) throws IOException {
        Actor actor = current.get();
        actor.requireAny("record.create", "record.view");
        return attachments.store(actor, file.getOriginalFilename(), file.getContentType(), file.getBytes());
    }

    @GetMapping("/attachments/{id}")
    public ResponseEntity<byte[]> download(@PathVariable("id") UUID id) {
        Actor actor = current.get();
        Attachment item = attachments.get(id);
        if (item.recordId == null ? !item.uploadedBy.equals(actor.id()) : records.find(actor, item.recordId) == null) {
            throw ApiException.notFound("The file");
        }
        // Always a download with a neutral type, so a file can never run as a page of this site.
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(item.fileName, StandardCharsets.UTF_8).build().toString()).body(item.content);
    }
}
