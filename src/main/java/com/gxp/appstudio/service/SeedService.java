package com.gxp.appstudio.service;

import com.gxp.appstudio.config.AppStudioProperties;
import com.gxp.appstudio.domain.AccessGrant;
import com.gxp.appstudio.domain.AccessGrantRepository;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.AppRecordRepository;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.domain.ApplicationRepository;
import com.gxp.appstudio.domain.ApplicationVersion;
import com.gxp.appstudio.domain.ApplicationVersionRepository;
import com.gxp.appstudio.domain.AssetAccess;
import com.gxp.appstudio.domain.AssetAccessRepository;
import com.gxp.appstudio.domain.AuditEntry;
import com.gxp.appstudio.domain.AuditEntryRepository;
import com.gxp.appstudio.domain.Delegation;
import com.gxp.appstudio.domain.DelegationRepository;
import com.gxp.appstudio.domain.InventoryItem;
import com.gxp.appstudio.domain.InventoryItemRepository;
import com.gxp.appstudio.domain.MasterItem;
import com.gxp.appstudio.domain.MasterItemRepository;
import com.gxp.appstudio.domain.RecordHistory;
import com.gxp.appstudio.domain.RecordHistoryRepository;
import com.gxp.appstudio.domain.RecordTask;
import com.gxp.appstudio.domain.RecordTaskRepository;
import com.gxp.appstudio.domain.Role;
import com.gxp.appstudio.domain.RoleRepository;
import com.gxp.appstudio.domain.Signature;
import com.gxp.appstudio.domain.SignatureRepository;
import com.gxp.appstudio.domain.UserAccount;
import com.gxp.appstudio.domain.UserAccountRepository;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Hashes;
import com.gxp.appstudio.engine.Json;
import com.gxp.appstudio.engine.Options;
import com.gxp.appstudio.engine.Values;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.GZIPInputStream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Fills an empty schema. It never runs on a schema that has users. */
@Service
public class SeedService {

    /** Masters every form can use. They exist, empty, from the first start so that entries can be added. */
    private static final List<String> FIRST_MASTERS = List.of("plant|HO|Head Office", "department|IT|IT", "designation|D1|Department Head", "priority|1|Critical", "priority|2|High", "priority|3|Medium",
            "priority|4|Low", "reason|R1|Correction of entry error", "reason|R2|Additional information", "reason|R3|Change requested by reviewer", "reason|R4|Process change");
    private static final String ACTIVE = "Active";

    private final UserAccountRepository users;
    private final RoleRepository roles;
    private final ApplicationRepository applications;
    private final ApplicationVersionRepository versions;
    private final AccessGrantRepository grants;
    private final AppRecordRepository records;
    private final RecordTaskRepository tasks;
    private final RecordHistoryRepository history;
    private final DelegationRepository delegations;
    private final MasterItemRepository masters;
    private final InventoryItemRepository inventory;
    private final AssetAccessRepository access;
    private final SignatureRepository signatures;
    private final AuditEntryRepository audits;
    private final AuditService audit;
    private final UserService userService;
    private final Clock clock;
    private final AppStudioProperties properties;

    public SeedService(UserAccountRepository users, RoleRepository roles, ApplicationRepository applications, ApplicationVersionRepository versions, AccessGrantRepository grants,
            AppRecordRepository records, RecordTaskRepository tasks, RecordHistoryRepository history, DelegationRepository delegations, MasterItemRepository masters,
            InventoryItemRepository inventory, AssetAccessRepository access, SignatureRepository signatures, AuditEntryRepository audits, AuditService audit, UserService userService, Clock clock,
            AppStudioProperties properties) {
        this.users = users;
        this.roles = roles;
        this.applications = applications;
        this.versions = versions;
        this.grants = grants;
        this.records = records;
        this.tasks = tasks;
        this.history = history;
        this.delegations = delegations;
        this.masters = masters;
        this.inventory = inventory;
        this.access = access;
        this.signatures = signatures;
        this.audits = audits;
        this.audit = audit;
        this.userService = userService;
        this.clock = clock;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public boolean empty() {
        return users.count() == 0;
    }

    private static String read(String resource) {
        try (InputStream raw = SeedService.class.getResourceAsStream(resource); InputStream in = resource.endsWith(".gz") ? new GZIPInputStream(raw) : raw) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Roles of the original application and one administrator, who has to change the password at the first sign-in. */
    @Transactional
    public void first(String id, String name, String password) {
        for (Map<String, Object> item : Values.maps(Json.parse(read("/reference-roles.json")))) {
            role(Values.text(item.get("name")), Values.text(item.get("description")), Values.text(item.get("scope")), Values.strings(item.get("permissions")));
        }
        UserAccount user = new UserAccount();
        user.id = id.toLowerCase(Locale.ROOT);
        user.name = name;
        user.status = ACTIVE;
        user.createdAt = clock.instant();
        user.roles = new TreeSet<>(Set.of("Platform Super Admin"));
        userService.setPassword(user, password, true);
        for (String line : FIRST_MASTERS) {
            String[] part = line.split("\\|");
            master(part[0], part[1], part[2], "", ACTIVE, Map.of());
        }
        audit.log(AuditService.SYSTEM, AuditService.Event.of("Platform set up", "", user.id));
    }

    private void role(String name, String description, String scope, List<String> permissions) {
        Role role = new Role();
        role.name = name;
        role.description = description;
        role.scope = scope.isEmpty() ? "all" : scope;
        role.permissions = new TreeSet<>(permissions);
        roles.save(role);
    }

    private void master(String type, String code, String name, String parent, String status, Map<String, Object> attributes) {
        MasterItem item = new MasterItem();
        item.type = type;
        item.code = code;
        item.name = name;
        item.parentCode = parent;
        item.status = status;
        item.attributes = new LinkedHashMap<>(attributes);
        masters.save(item);
    }

    /** The sample data of the original application, with its audit trail and signatures as they are. For tests and training only. */
    @Transactional
    public void demo(String password) {
        Map<String, Object> world = Json.parseObject(read("/demo/workspace.json.gz"));
        for (Map<String, Object> item : Values.maps(world.get("roles"))) {
            role(Values.text(item.get("n")), Values.text(item.get("d")), Values.text(item.get("scope")), Values.strings(item.get("p")));
        }
        demoUsers(Values.maps(world.get("users")), password);
        demoMasters(Values.map(world.get("m")));
        Map<String, FormDefinition> forms = demoApplications(Values.maps(world.get("apps")));
        demoRecords(Values.maps(world.get("recs")), forms);
        demoAccess(world);
        demoEvidence(world);
    }

    private void demoUsers(List<Map<String, Object>> items, String password) {
        String hash = null;
        for (Map<String, Object> item : items) {
            UserAccount user = new UserAccount();
            user.id = Values.text(item.get("id"));
            user.name = Values.text(item.get("name"));
            user.employeeId = Values.text(item.get("emp"));
            user.email = Values.text(item.get("email"));
            user.status = Values.text(item.get("status"));
            user.createdAt = clock.instant();
            user.roles = new TreeSet<>(Values.strings(item.get("roles")));
            if (hash == null) {
                userService.setPassword(user, password, false);
                hash = user.passwordHash;
            } else {
                user.passwordHash = hash;
                user.passwordChangedAt = clock.instant();
                user.mustChangePassword = false;
                users.save(user);
            }
        }
    }

    private static Map<String, Object> without(Map<String, Object> row, String... keys) {
        Map<String, Object> rest = new LinkedHashMap<>(row);
        rest.keySet().removeAll(Set.of(keys));
        return rest;
    }

    private void demoMasters(Map<String, Object> all) {
        all.forEach((type, rows) -> {
            for (Map<String, Object> row : Values.maps(rows)) {
                if ("asset".equals(type)) {
                    asset(row);
                } else {
                    String code = Values.text(row.get("code"));
                    master(type, code.isEmpty() ? Values.text(row.get("id")) : code, Values.text(row.get("name")), Values.text(row.get("parent")), Values.text(row.get("st")),
                            without(row, "code", "name", "parent", "st"));
                }
            }
        });
    }

    private void asset(Map<String, Object> row) {
        InventoryItem item = item("ASSET", Values.text(row.get("code")), row, "In use");
        item.category = Values.text(row.get("type"));
        item.gxpCritical = !Options.STANDARD_CONTROLS.equals(item.code);
        item.responsible = Values.text(row.get("sowner"));
        item.attributes = without(row, "code", "name", "type", "plant", "st");
        inventory.save(item);
    }

    private InventoryItem item(String kind, String code, Map<String, Object> row, String status) {
        InventoryItem item = new InventoryItem();
        item.kind = kind;
        item.code = code;
        item.name = Values.text(row.getOrDefault("name", row.get("title")));
        item.plant = Values.text(row.get("plant"));
        item.status = status;
        item.updatedBy = AuditService.SYSTEM;
        item.updatedAt = clock.instant();
        return item;
    }

    private Map<String, FormDefinition> demoApplications(List<Map<String, Object>> items) {
        Map<String, FormDefinition> forms = new HashMap<>();
        for (Map<String, Object> item : items) {
            Application application = new Application();
            application.id = Values.text(item.get("id"));
            application.code = Values.text(item.get("code"));
            application.name = Values.text(item.get("name"));
            application.description = Values.text(item.get("desc"));
            application.category = Values.number(item.get("cat")).intValue();
            application.status = Values.text(item.get("st"));
            application.ownerId = Values.text(item.get("owner"));
            application.grantOnly = "grant".equals(item.get("amode"));
            application.liveVersion = Values.text(item.get("live"));
            applications.save(application);
            for (Map<String, Object> design : Values.maps(item.get("versions"))) {
                ApplicationVersion version = new ApplicationVersion();
                version.applicationId = application.id;
                version.versionNo = Values.text(design.get("v"));
                version.config = Values.map(design.get("cfg"));
                version.configHash = Hashes.sha256(Json.canonical(version.config));
                version.notes = Values.text(design.get("notes"));
                version.publishedBy = Values.text(design.get("by"));
                version.publishedAt = instant(design.get("ts"));
                versions.save(version);
                forms.put(application.id + "|" + version.versionNo + "|", FormDefinition.of(version.config, application.name, ""));
                Values.maps(version.config.get("forms")).forEach(form -> forms.put(application.id + "|" + version.versionNo + "|" + form.get("id"),
                        FormDefinition.of(version.config, "", Values.text(form.get("id")))));
            }
            sequence(application.id, "", item.get("seq"));
            Values.map(item.get("fseq")).forEach((form, last) -> sequence(application.id, form, last));
        }
        return forms;
    }

    private void sequence(String application, String form, Object last) {
        double wanted = Values.truthy(last) ? Values.number(last) : 0;
        for (int i = 0; i < wanted; i++) {
            records.nextNumber(application, form);
        }
    }

    private static Instant instant(Object millis) {
        return Values.truthy(millis) ? Instant.ofEpochMilli(Values.number(millis).longValue()) : null;
    }

    private static LocalDate date(Object value) {
        return Values.blank(value) ? null : LocalDate.parse(Values.text(value));
    }

    private void demoRecords(List<Map<String, Object>> items, Map<String, FormDefinition> forms) {
        for (Map<String, Object> item : items) {
            FormDefinition form = forms.get(item.get("app") + "|" + item.get("ver") + "|" + Values.text(item.get("form")));
            AppRecord record = new AppRecord();
            record.id = Values.text(item.get("id"));
            record.applicationId = Values.text(item.get("app"));
            record.formId = Values.text(item.get("form"));
            record.versionNo = Values.text(item.get("ver"));
            record.revision = Values.number(item.get("rev")).intValue();
            record.status = Values.text(item.get("st"));
            record.data = Values.map(item.get("d"));
            record.queue = new ArrayList<>(Values.maps(item.get("q")));
            record.locked = Values.truthy(item.get("lock"));
            record.subject = form.subject(record.data);
            record.plant = Values.text(item.get("plant"));
            record.department = Values.text(item.get("dept"));
            record.createdBy = Values.text(item.get("by"));
            record.createdAt = instant(item.get("ts"));
            record.updatedAt = instant(item.get("up"));
            record.submittedAt = instant(item.get("subAt"));
            record.completedAt = instant(item.get("end"));
            records.save(record);
            Values.maps(item.get("dn")).forEach(done -> tasks.save(task(record, form, done, false)));
            Values.maps(item.get("pend")).forEach(open -> tasks.save(task(record, form, open, true)));
            for (Map<String, Object> line : Values.maps(item.get("h"))) {
                RecordHistory entry = new RecordHistory();
                entry.recordId = record.id;
                entry.at = instant(line.get("ts"));
                entry.userId = Values.text(line.get("u"));
                entry.action = Values.text(line.get("a"));
                entry.comment = Values.text(line.get("c"));
                history.save(entry);
            }
            if (record.id.startsWith("INS-")) {
                instrument(record);
            }
        }
    }

    private static RecordTask task(AppRecord record, FormDefinition form, Map<String, Object> item, boolean open) {
        RecordTask task = new RecordTask();
        List<?> by = open ? Values.list(item.get("by")) : List.of("user", Values.text(item.get("u")));
        task.recordId = record.id;
        task.revision = record.revision;
        task.stepId = Values.text(item.get("sid"));
        task.name = Values.text(item.get("n"));
        task.actorType = Values.text(by.get(0));
        task.actorValue = by.size() > 1 ? Values.text(by.get(1)) : "";
        task.assignedTo = Values.blank(item.get("to")) ? null : Values.text(item.get("to"));
        task.meaning = Values.truthy(item.get("mean")) ? Values.text(item.get("mean")) : "Approved";
        task.signatureRequired = !open || item.get("es") == null || Values.truthy(item.get("es"));
        task.justificationRequired = Values.truthy(item.get("jr"));
        task.escalateTo = Values.text(item.get("up"));
        task.createdAt = instant(open ? item.get("ts") : item.getOrDefault("s", item.get("ts")));
        task.dueAt = instant(item.getOrDefault("due", item.get("ts")));
        task.status = open ? WorkflowService.OPEN : Map.of("approve", "Approved", "return", "Returned", "reject", "Rejected").get(Values.text(item.get("dec")));
        if (open) {
            task.escalatedAt = instant(item.get("esc"));
            task.remindedAt = instant(item.get("rem"));
        } else {
            task.decidedBy = Values.text(item.get("u"));
            task.decidedAt = instant(item.get("ts"));
            task.comment = Values.text(item.get("c"));
        }
        return task;
    }

    private void instrument(AppRecord record) {
        Map<String, Object> data = record.data;
        InventoryItem item = item("INSTRUMENT", Values.text(data.get("tag")), data, "In use");
        item.category = Values.text(data.get("parameter"));
        item.location = Values.text(data.get("location"));
        item.serialNo = Values.text(data.get("serial"));
        item.gxpCritical = !"Not critical".equals(data.get("criticality"));
        item.responsible = Values.text(data.get("owner"));
        item.nextDue = date(data.get("next"));
        item.attributes = new LinkedHashMap<>(Map.of("record", record.id));
        for (String key : List.of("make", "model", "equipment", "rmin", "rmax", "unit", "limit", "frequency", "last")) {
            if (!Values.blank(data.get(key))) {
                item.attributes.put(key, data.get(key));
            }
        }
        inventory.save(item);
    }

    private void demoAccess(Map<String, Object> world) {
        for (Map<String, Object> item : Values.maps(world.get("acc"))) {
            AssetAccess held = new AssetAccess();
            held.employeeId = Values.text(item.get("emp"));
            held.assetCode = Values.text(item.get("asset"));
            held.roleName = Values.text(item.get("role"));
            held.fromDate = date(item.get("from"));
            held.tillDate = date(item.get("till"));
            held.requestId = Values.text(item.get("req"));
            held.accountId = Values.text(item.get("acct"));
            held.status = Set.of(ACTIVE, "Expired").contains(Values.text(item.get("st"))) ? Values.text(item.get("st")) : "Revoked";
            held.createdAt = instant(item.get("ts"));
            access.save(held);
        }
        for (Map<String, Object> item : Values.maps(world.get("agr"))) {
            if (!applications.existsById(Values.text(item.get("app")))) {
                continue;
            }
            AccessGrant grant = new AccessGrant();
            grant.userId = Values.text(item.get("u"));
            grant.applicationId = Values.text(item.get("app"));
            grant.formId = Values.text(item.get("fm"));
            grant.capabilities = String.join(",", Values.strings(item.get("caps")));
            grant.blocked = Values.truthy(item.get("blk"));
            grant.expiresOn = date(item.get("exp"));
            grant.reason = Values.text(item.get("why"));
            grant.grantedBy = Values.text(item.get("by"));
            grant.grantedAt = instant(item.get("ts"));
            grant.status = Set.of(ACTIVE, "Expired").contains(Values.text(item.get("st"))) ? Values.text(item.get("st")) : "Revoked";
            grants.save(grant);
        }
        for (Map<String, Object> item : Values.maps(world.get("deleg"))) {
            Delegation delegation = new Delegation();
            delegation.fromUser = Values.text(item.get("who"));
            delegation.toUser = Values.text(item.get("to"));
            delegation.applicationId = Values.text(item.get("app"));
            delegation.startsOn = date(item.get("from"));
            delegation.endsOn = date(item.get("till"));
            delegation.reason = Values.text(item.get("why"));
            delegation.ended = Values.truthy(item.get("end"));
            delegations.save(delegation);
        }
    }

    private void demoEvidence(Map<String, Object> world) {
        for (Map<String, Object> item : Values.maps(world.get("sigs"))) {
            Signature signature = new Signature();
            signature.id = Values.text(item.get("id"));
            signature.userId = Values.text(item.get("u"));
            signature.userName = Values.text(item.get("name"));
            signature.reference = Values.text(item.get("ref"));
            signature.revision = Values.text(item.get("rev"));
            signature.meaning = Values.text(item.get("mean"));
            signature.dataHash = Values.text(item.get("dh"));
            signature.comment = Values.text(item.get("c"));
            signature.applicationId = Values.text(item.get("app"));
            signature.signedAtMs = Values.number(item.get("ts")).longValue();
            signature.seal = Values.text(item.get("sh"));
            signatures.save(signature);
            signatures.nextNumber();
        }
        List<AuditEntry> entries = new ArrayList<>();
        for (Map<String, Object> item : Values.maps(world.get("audit"))) {
            AuditEntry entry = new AuditEntry();
            entry.seq = Values.number(item.get("n")).longValue();
            entry.atMs = Values.number(item.get("ts")).longValue();
            entry.userId = Values.text(item.get("u"));
            entry.action = Values.text(item.get("act"));
            entry.applicationId = Values.text(item.get("app"));
            entry.reference = Values.text(item.get("ref"));
            entry.field = Values.text(item.get("field"));
            entry.oldValue = Values.text(item.get("old"));
            entry.newValue = Values.text(item.get("nw"));
            entry.reason = Values.text(item.get("why"));
            entry.prevHash = Values.text(item.get("prev"));
            entry.hash = Values.text(item.get("hash"));
            entries.add(entry);
        }
        audits.saveAll(entries);
        audit.log(AuditService.SYSTEM, AuditService.Event.of("Sample data loaded", "", properties.timeZone()));
    }
}
