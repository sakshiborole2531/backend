package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.ApplicationRepository;
import com.gxp.appstudio.domain.ApplicationVersion;
import com.gxp.appstudio.domain.ApplicationVersionRepository;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Applications in use and their published versions. */
@Service
public class ApplicationService {

    private final ApplicationRepository applications;
    private final ApplicationVersionRepository versions;
    private final AuditService audit;
    /** Published versions never change, so they are kept after the first read. */
    private final Map<String, Map<String, Object>> configs = new ConcurrentHashMap<>();

    public ApplicationService(ApplicationRepository applications, ApplicationVersionRepository versions, AuditService audit) {
        this.applications = applications;
        this.versions = versions;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<Application> all() {
        return applications.findAllByOrderByName();
    }

    @Transactional(readOnly = true)
    public Application get(String id) {
        return applications.findById(id).orElseThrow(() -> ApiException.notFound("The application"));
    }

    @Transactional(readOnly = true)
    public Application byCode(String code) {
        return applications.findByCode(code).orElseThrow(() -> ApiException.notFound("The application " + code));
    }

    @Transactional(readOnly = true)
    public List<ApplicationVersion> versions(String id) {
        return versions.findByApplicationIdOrderByPublishedAtDesc(id);
    }

    /** The design of a version. Callers must not change the result. */
    public Map<String, Object> config(String applicationId, String version) {
        String key = applicationId + "|" + version;
        Map<String, Object> known = configs.get(key);
        if (known != null) {
            return known;
        }
        Map<String, Object> config = versions.findByApplicationIdAndVersionNo(applicationId, version).orElseThrow(() -> ApiException.notFound("Version " + version)).config;
        configs.put(key, config);
        return config;
    }

    public Map<String, Object> live(Application application) {
        return config(application.id, application.liveVersion);
    }

    /** The form a new record gets. */
    public FormDefinition form(Application application, String formId) {
        return definition(live(application), application.name, formId);
    }

    /** The form a record was made with. */
    public FormDefinition form(AppRecord record) {
        return definition(config(record.applicationId, record.versionNo), get(record.applicationId).name, record.formId);
    }

    private static FormDefinition definition(Map<String, Object> config, String name, String formId) {
        try {
            return FormDefinition.of(config, name, formId);
        } catch (IllegalArgumentException e) {
            throw ApiException.notFound("The form");
        }
    }

    public List<FormDefinition> forms(Application application) {
        List<FormDefinition> forms = new ArrayList<>();
        forms.add(form(application, ""));
        for (Map<String, Object> form : Values.maps(live(application).get("forms"))) {
            forms.add(form(application, Values.text(form.get("id"))));
        }
        return forms;
    }

    /**
     * Calibration and project management have calculation engines of their own (readings, master schedule, Gantt chart).
     * Those still run only in the Studio, so their records can be read here but not changed.
     */
    public boolean readOnly(Application application) {
        Map<String, Object> config = live(application);
        return Values.truthy(config.get("cal")) || Values.truthy(config.get("pm"));
    }

    public void requireOpen(Application application) {
        if (!"Released".equals(application.status)) {
            throw ApiException.conflict(application.name + " is " + application.status.toLowerCase(java.util.Locale.ROOT) + ". Records cannot be changed.");
        }
        if (readOnly(application)) {
            throw ApiException.conflict(application.name + " uses a calculation engine that runs only in the Studio. Its records can be read here but not changed.");
        }
    }

    @Transactional
    public Application setStatus(Actor actor, String id, String status, String reason) {
        actor.require("admin.config");
        Application application = get(id);
        if (!Set.of("Released", "Deactivated", "Retired").contains(status) || "Retired".equals(application.status)) {
            throw ApiException.invalid("Released and deactivated applications can be released, deactivated or retired. Retired is final.");
        }
        audit.log(actor.id(), Event.of("Application status changed", id, application.name).change(application.status, status).why(reason));
        application.status = status;
        return applications.save(application);
    }

    /** What the browser needs to draw the forms. Workflow and rule details stay on the server. */
    public Map<String, Object> layout(FormDefinition form) {
        Map<String, Object> layout = new LinkedHashMap<>();
        layout.put("id", form.formId());
        layout.put("name", form.name());
        layout.put("fields", form.fields());
        layout.put("steps", form.workflow().stream().map(step -> Values.text(step.get("n"))).toList());
        layout.put("signature", form.setting("esign"));
        layout.put("recall", form.setting("recall"));
        layout.put("buttons", form.flows("button").stream().map(flow -> Map.of("id", Values.text(flow.get("id")), "name", Values.text(flow.get("n")))).toList());
        layout.put("schedule", form.schedule());
        return layout;
    }
}
