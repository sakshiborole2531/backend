package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.ApplicationRelease;
import com.gxp.appstudio.domain.ApplicationReleaseRepository;
import com.gxp.appstudio.domain.ApplicationRepository;
import com.gxp.appstudio.domain.ApplicationVersion;
import com.gxp.appstudio.domain.ApplicationVersionRepository;
import com.gxp.appstudio.domain.StudioDocument;
import com.gxp.appstudio.domain.StudioDocumentRepository;
import com.gxp.appstudio.engine.Flows;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Hashes;
import com.gxp.appstudio.engine.Json;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The design workspace. Each designer has their own, saved exactly as the original application stores it. Records in it are
 * test records. A design becomes live only through a release that a second person approves.
 */
@Service
public class StudioService {

    private static final Pattern KEY = Pattern.compile("core|masters|(app|recs)-[A-Za-z0-9_]{1,30}|audit-\\d{1,6}");
    private static final Pattern CODE = Pattern.compile("[A-Z]{2,5}");
    private static final int MAX_DOCUMENT = 16_000_000;
    private static final int MAX_DOCUMENTS = 2_000;
    private static final Set<String> STEPS = Set.of("approval", "parallel", "cond", "note", "api", "delay");
    private static final Set<String> ACTIONS = Set.of("set", "calc", "show", "hide", "require", "block", "route", "escalate", "notify", "lock", "api", "lookup");
    private static final String PENDING = "Pending";

    /** An application of the workspace that is deployed to its production environment there. */
    public record Candidate(String key, String code, String name, String version, String liveVersion, String state, List<String> problems) {
    }

    private final StudioDocumentRepository documents;
    private final ApplicationRepository applications;
    private final ApplicationVersionRepository versions;
    private final ApplicationReleaseRepository releases;
    private final SignatureService signatures;
    private final NotificationService notifications;
    private final AuditService audit;
    private final Clock clock;

    public StudioService(StudioDocumentRepository documents, ApplicationRepository applications, ApplicationVersionRepository versions, ApplicationReleaseRepository releases, SignatureService signatures,
            NotificationService notifications, AuditService audit, Clock clock) {
        this.documents = documents;
        this.applications = applications;
        this.versions = versions;
        this.releases = releases;
        this.signatures = signatures;
        this.notifications = notifications;
        this.audit = audit;
        this.clock = clock;
    }

    private static void enter(Actor actor) {
        actor.requireAny("app.create", "app.design", "wf.design", "app.publish", "val.edit", "val.review", "val.approve", "change.manage", "integ.manage", "repo.manage", "admin.config");
    }

    @Transactional(readOnly = true)
    public Map<String, String> load(Actor actor) {
        enter(actor);
        Map<String, String> all = new HashMap<>();
        documents.findByUserId(actor.id()).forEach(item -> all.put(item.docKey, item.content));
        return all;
    }

    @Transactional
    public void save(Actor actor, String key, String content) {
        enter(actor);
        if (!KEY.matcher(key).matches()) {
            throw ApiException.invalid("The name of this workspace part is not known.");
        }
        if (content.length() > MAX_DOCUMENT) {
            throw ApiException.invalid("This part of the workspace is too large to save.");
        }
        StudioDocument.Key id = new StudioDocument.Key(actor.id(), key);
        StudioDocument item = documents.findById(id).orElse(null);
        if (item == null) {
            if (documents.findByUserId(actor.id()).size() >= MAX_DOCUMENTS) {
                throw ApiException.invalid("The workspace is full.");
            }
            item = new StudioDocument();
            item.userId = actor.id();
            item.docKey = key;
        }
        item.content = content;
        item.updatedAt = clock.instant();
        documents.save(item);
    }

    @Transactional
    public void delete(Actor actor, String key) {
        enter(actor);
        documents.findById(new StudioDocument.Key(actor.id(), key)).ifPresent(documents::delete);
    }

    /** Throws the workspace away. The next visit to the Studio starts with the sample workspace. */
    @Transactional
    public void reset(Actor actor, String reason) {
        enter(actor);
        documents.deleteAll(documents.findByUserId(actor.id()));
        audit.log(actor.id(), Event.of("Studio workspace reset", "", actor.id()).why(reason));
    }

    // ------------------------------------------------------------------ release

    @Transactional(readOnly = true)
    public List<Candidate> candidates(Actor actor) {
        enter(actor);
        List<Candidate> all = new ArrayList<>();
        for (StudioDocument item : documents.findByUserId(actor.id())) {
            if (item.docKey.startsWith("app-")) {
                Map<String, Object> design = Json.parseObject(item.content);
                String code = Values.text(design.get("code"));
                String version = Values.text(Values.map(design.get("env")).get("PROD"));
                Application live = applications.findByCode(code).orElse(null);
                String state = version.isEmpty() ? "Not released in the Studio" : releases.findByStatus(PENDING).stream().anyMatch(release -> release.code.equals(code)) ? "Release requested"
                        : live != null && versions.findByApplicationIdAndVersionNo(live.id, version).isPresent() ? "Live" : "Ready";
                all.add(new Candidate(item.docKey, code, Values.text(design.get("name")), version, live == null ? "" : live.liveVersion, state,
                        "Ready".equals(state) ? problems(design, config(design, version)) : List.of()));
            }
        }
        return all.stream().sorted((one, two) -> one.name().compareToIgnoreCase(two.name())).toList();
    }

    private static Map<String, Object> config(Map<String, Object> design, String version) {
        return Values.maps(design.get("versions")).stream().filter(item -> version.equals(item.get("v"))).map(item -> Values.map(item.get("cfg"))).findFirst().orElse(Map.of());
    }

    /** Reasons why a design cannot go live. The checks of the designer run in the browser, so the important ones run here again. */
    private static List<String> problems(Map<String, Object> design, Map<String, Object> config) {
        List<String> problems = new ArrayList<>();
        if (!CODE.matcher(Values.text(design.get("code"))).matches()) {
            problems.add("The application code needs two to five capital letters.");
        }
        if (Values.text(design.get("name")).isBlank() || Values.text(design.get("name")).length() > 160) {
            problems.add("The application needs a name of up to 160 characters.");
        }
        if (Values.strings(config.get("access")).isEmpty() && !"grant".equals(design.get("amode"))) {
            problems.add("At least one role needs access.");
        }
        List<FormDefinition> forms = new ArrayList<>(List.of(FormDefinition.of(config, "Main form", "")));
        Values.maps(config.get("forms")).forEach(form -> forms.add(FormDefinition.of(config, "", Values.text(form.get("id")))));
        for (FormDefinition form : forms) {
            if (form.inputs().isEmpty()) {
                problems.add(form.name() + " has no fields.");
            }
            // As in the designer, only the main form must have an approval. Other forms may close on submission.
            if (form.formId().isEmpty() && !approves(form.workflow())) {
                problems.add("The workflow has no approval step.");
            }
            form.workflow().forEach(step -> checkStep(form, step, problems));
            form.rules().forEach(rule -> List.of("do", "els").forEach(part -> Values.list(rule.get(part)).stream().map(action -> Values.text(Values.list(action).getFirst()))
                    .filter(action -> !ACTIONS.contains(action)).forEach(action -> problems.add(form.name() + ": the rule action " + action + " is not available on the server."))));
            List.of("submit", "approved", "button").forEach(event -> form.flows(event).forEach(flow -> Values.maps(flow.get("steps")).stream().map(step -> Values.text(step.get("t")))
                    .filter(step -> !Flows.SUPPORTED.contains(step)).forEach(step -> problems.add(form.name() + ": the logic flow step " + step + " is not available on the server."))));
        }
        return problems;
    }

    private static boolean approves(List<Map<String, Object>> steps) {
        return steps.stream().anyMatch(step -> Set.of("approval", "parallel").contains(Values.text(step.get("t"))) || approves(Values.maps(step.get("then"))) || approves(Values.maps(step.get("els"))));
    }

    private static void checkStep(FormDefinition form, Map<String, Object> step, List<String> problems) {
        if (!STEPS.contains(Values.text(step.get("t")))) {
            problems.add(form.name() + ": the workflow step " + step.get("n") + " has a type that is not available on the server.");
        }
        Values.maps(step.get("then")).forEach(next -> checkStep(form, next, problems));
        Values.maps(step.get("els")).forEach(next -> checkStep(form, next, problems));
    }

    @Transactional
    public ApplicationRelease request(Actor actor, String key, String notes) {
        actor.require("app.publish");
        StudioDocument item = documents.findById(new StudioDocument.Key(actor.id(), key)).filter(found -> found.docKey.startsWith("app-")).orElseThrow(() -> ApiException.notFound("The design"));
        Candidate candidate = candidates(actor).stream().filter(found -> found.key().equals(key)).findFirst().orElseThrow(() -> ApiException.notFound("The design"));
        if (!"Ready".equals(candidate.state())) {
            throw ApiException.conflict(candidate.name() + " cannot be released now: " + candidate.state() + ".");
        }
        if (!candidate.problems().isEmpty()) {
            throw ApiException.invalid(String.join(" ", candidate.problems()));
        }
        Map<String, Object> design = Json.parseObject(item.content);
        ApplicationRelease release = new ApplicationRelease();
        release.code = candidate.code();
        release.name = candidate.name();
        String description = Values.text(design.get("desc"));
        release.description = description.length() > 600 ? description.substring(0, 600) : description;
        Double category = Values.number(design.get("cat"));
        release.category = category == null ? null : category.intValue();
        release.grantOnly = "grant".equals(design.get("amode"));
        release.versionNo = candidate.version();
        release.config = connect(actor, Values.text(design.get("id")), Json.copyMap(config(design, candidate.version())));
        release.configHash = Hashes.sha256(Json.canonical(release.config));
        release.notes = notes;
        release.requestedBy = actor.id();
        release.requestedAt = clock.instant();
        release.status = PENDING;
        releases.save(release);
        audit.log(actor.id(), Event.of("Release requested", "", release.name).change(candidate.liveVersion(), release.versionNo + ", SHA-256 " + release.configHash).why(notes));
        notifications.send("QA Approver", "Approval alert", release.name + " version " + release.versionNo + " waits for its release.", "");
        return release;
    }

    /** Logic flows name other applications by their workspace ID. Here they get the ID of the live application with the same code. */
    private Map<String, Object> connect(Actor actor, String ownId, Map<String, Object> config) {
        Map<String, String> codes = new HashMap<>();
        documents.findByUserId(actor.id()).stream().filter(item -> item.docKey.startsWith("app-")).map(item -> Json.parseObject(item.content))
                .forEach(design -> codes.put(Values.text(design.get("id")), Values.text(design.get("code"))));
        List<Object> flows = new ArrayList<>(Values.list(config.get("flows")));
        Values.maps(config.get("forms")).forEach(form -> flows.addAll(Values.list(form.get("flows"))));
        for (Object flow : flows) {
            for (Map<String, Object> step : Values.maps(Values.map(flow).get("steps"))) {
                String target = Values.text(step.get("app"));
                if (target.isEmpty()) {
                    continue;
                }
                String code = codes.get(target);
                step.put("app", target.equals(ownId) ? "@self" : applications.findByCode(code == null ? "" : code).map(live -> live.id)
                        .orElseThrow(() -> ApiException.invalid("A logic flow creates records in an application that is not live yet. Release that application first.")));
            }
        }
        return config;
    }

    @Transactional(readOnly = true)
    public List<ApplicationRelease> releases(Actor actor) {
        enter(actor);
        return releases.findAllByOrderByRequestedAtDesc();
    }

    /** The second pair of eyes: another person with the right to approve releases signs with their password. */
    @Transactional
    public ApplicationRelease decide(Actor actor, Long id, boolean approve, String comment, Integer version) {
        actor.require("val.approve");
        ApplicationRelease release = releases.findById(id).orElseThrow(() -> ApiException.notFound("The release"));
        ApiException.checkVersion(version, release.version);
        if (!PENDING.equals(release.status)) {
            throw ApiException.conflict("This release was already decided.");
        }
        if (release.requestedBy.equals(actor.id())) {
            throw ApiException.denied("The person who requested a release cannot approve it.");
        }
        if (!Hashes.sha256(Json.canonical(release.config)).equals(release.configHash)) {
            throw ApiException.conflict("The stored design does not match its hash. Request the release again.");
        }
        if (!approve && comment.isBlank()) {
            throw ApiException.invalid("Give a comment.", Map.of("comment", "A comment is required."));
        }
        String applicationId = approve ? publish(actor, release) : "";
        release.status = approve ? "Approved" : "Rejected";
        release.decidedBy = actor.id();
        release.decidedAt = clock.instant();
        release.comment = comment;
        signatures.sign(actor.user(), applicationId, release.name + " " + release.versionNo, release.versionNo, approve ? "Approved" : "Rejected", release.configHash, comment);
        audit.log(actor.id(), Event.of(approve ? "Release approved" : "Release rejected", applicationId, release.name).change(PENDING, release.status + ", version " + release.versionNo).why(comment));
        notifications.send(release.requestedBy, approve ? "Completion" : "Rejection", release.name + " version " + release.versionNo + " was " + (approve ? "released." : "rejected."), "");
        return releases.save(release);
    }

    private String publish(Actor actor, ApplicationRelease release) {
        Application application = applications.findByCode(release.code).orElse(null);
        Application sameName = applications.findByName(release.name).orElse(null);
        if (sameName != null && (application == null || !sameName.id.equals(application.id))) {
            throw ApiException.conflict("Another live application has the name " + release.name + ".");
        }
        if (application == null) {
            application = new Application();
            application.id = "a" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            application.code = release.code;
            application.ownerId = release.requestedBy;
        } else if ("Retired".equals(application.status)) {
            throw ApiException.conflict(application.name + " is retired.");
        } else if (versions.findByApplicationIdAndVersionNo(application.id, release.versionNo).isPresent()) {
            throw ApiException.conflict("Version " + release.versionNo + " is already live or was live before.");
        }
        application.name = release.name;
        application.description = release.description;
        application.category = release.category;
        application.grantOnly = release.grantOnly;
        application.status = "Released";
        application.liveVersion = release.versionNo;
        applications.saveAndFlush(application);
        ApplicationVersion next = new ApplicationVersion();
        next.applicationId = application.id;
        next.versionNo = release.versionNo;
        next.config = self(release.config, application.id);
        next.configHash = Hashes.sha256(Json.canonical(next.config));
        next.notes = release.notes;
        next.publishedBy = actor.id();
        next.publishedAt = clock.instant();
        versions.save(next);
        return application.id;
    }

    private static Map<String, Object> self(Map<String, Object> config, String id) {
        return Json.parseObject(Json.text(config).replace("\"app\":\"@self\"", "\"app\":\"" + id + "\""));
    }
}
