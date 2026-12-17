package com.unichem.inventory.service;

import com.unichem.inventory.domain.*;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.*;
import com.unichem.inventory.web.NotFoundException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/** Ownership â†’ Action â†’ Closure workflow with escalation and own-function authorization. */
@Service
public class ActionService {
    private static final Logger log = LoggerFactory.getLogger(ActionService.class);
    private final ActionItemRepository repo;
    private final InventoryItemRepository inventory;
    private final InventoryService inv;
    private final CalcService calc;
    private final SettingsService settings;
    private final CurrentUserService current;
    private final AuditService audit;
    private final ResponsibleFunctionRepository functionRepo;
    private final ResponsiblePersonRepository personRepo;
    private final ActionEmailService actionEmailService;
    @PersistenceContext
    private EntityManager em;

    public ActionService(
            ActionItemRepository repo,
            InventoryItemRepository inventory,
            InventoryService inv,
            CalcService calc,
            SettingsService settings,
            CurrentUserService current,
            AuditService audit) {
        this(repo, inventory, inv, calc, settings, current, audit, null, null, null);
    }

    public ActionService(
            ActionItemRepository repo,
            InventoryItemRepository inventory,
            InventoryService inv,
            CalcService calc,
            SettingsService settings,
            CurrentUserService current,
            AuditService audit,
            ResponsibleFunctionRepository functionRepo,
            ResponsiblePersonRepository personRepo) {
        this(repo, inventory, inv, calc, settings, current, audit, functionRepo, personRepo, null);
    }

    @Autowired
    public ActionService(
            ActionItemRepository repo,
            InventoryItemRepository inventory,
            InventoryService inv,
            CalcService calc,
            SettingsService settings,
            CurrentUserService current,
            AuditService audit,
            @Autowired(required = false) ResponsibleFunctionRepository functionRepo,
            @Autowired(required = false) ResponsiblePersonRepository personRepo,
            @Autowired(required = false) @org.springframework.context.annotation.Lazy ActionEmailService actionEmailService) {
        this.repo = repo;
        this.inventory = inventory;
        this.inv = inv;
        this.calc = calc;
        this.settings = settings;
        this.current = current;
        this.audit = audit;
        this.functionRepo = functionRepo;
        this.personRepo = personRepo;
        this.actionEmailService = actionEmailService;
    }

    public static boolean overdue(ActionItem a) {
        return !"Closed".equalsIgnoreCase(a.getStage()) && !"CLOSED".equalsIgnoreCase(a.getStatus())
                && a.getTargetDate() != null && a.getTargetDate().isBefore(LocalDate.now());
    }

    public static Integer daysLeft(ActionItem a) {
        if (a.getTargetDate() == null) return null;
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) {
            LocalDate ref = a.getClosedDate() != null ? a.getClosedDate() : LocalDate.now();
            return (int) ChronoUnit.DAYS.between(ref, a.getTargetDate());
        }
        return (int) ChronoUnit.DAYS.between(LocalDate.now(), a.getTargetDate());
    }

    /** Overdue â†’ L1 Function Head; overdue more than 14 days â†’ L2 Plant Head. */
    public static String escalation(ActionItem a) {
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) return "";
        if (a.getEscalationStatus() != null && !a.getEscalationStatus().isBlank()) return a.getEscalationStatus();
        Integer d = daysLeft(a);
        if (d == null) return "No target date";
        if (d < -14) return "L2 \u00B7 Plant Head";
        if (d < 0) return "L1 \u00B7 Function Head";
        if (d <= 7) return "Due \u22647d";
        return "On track";
    }

    public static String defaultFn(CalcItem x) {
        if (x == null) return "Stores";
        if ("Consumable".equals(x.matType())) return switch (x.dept() == null ? "" : x.dept()) {
            case "Production" -> "Production"; case "Engineering" -> "Engineering"; case "QC" -> "QC"; case "EHS" -> "EHS"; default -> "Stores"; };
        if (x.flags().contains("EXP") || x.flags().contains("EXPD") || x.flags().contains("QH")) return "QC";
        return switch (x.matType()) {
            case "Intermediate", "Semi-Finished Goods", "Recovered Solvent" -> "Production";
            case "Finished Goods" -> "Planning";
            default -> "Stores";
        };
    }

    public static String[] suggest(CalcItem x) {
        if (x == null) return new String[]{"Other approved corrective action", ""};
        List<String> f = x.flags(); String b = x.batch() == null ? "" : x.batch();
        if (f.contains("EXPD")) return new String[]{"Disposal/write-off review", "Review expired batch " + b + " of " + x.code() + " for disposal / write-off"};
        if (f.contains("EXP")) return x.rsl() <= 60
                ? new String[]{"Priority consumption", "Consume " + x.code() + " batch " + b + " in next production campaign"}
                : new String[]{"Expiry/retest review", "Initiate " + x.dateType().toLowerCase() + " review for " + x.code() + " batch " + b};
        if (f.contains("BLK")) return new String[]{"Disposal/write-off review", "Disposition decision on blocked stock â€” " + (x.blockReason() == null ? "reason to be confirmed" : x.blockReason())};
        if (f.contains("QH")) return new String[]{"Expiry/retest review", "Expedite QC release of " + x.code() + " batch " + b};
        if (f.contains("NM") || f.contains("LL")) return "Engineering".equals(x.dept())
                ? new String[]{"Engineering consumption planning", "Plan consumption of " + x.name() + " in upcoming maintenance"}
                : new String[]{"Inventory rationalization", "Rationalise idle " + x.name() + "; transfer or stop re-ordering"};
        if (f.contains("AGED")) return new String[]{"Production utilization", "Plan utilisation of aged " + x.code() + " in next batch"};
        return new String[]{"Other approved corrective action", ""};
    }

    public static Sort resolveSort(String sortBy, String sortDirection) {
        String dir = (sortDirection != null && "desc".equalsIgnoreCase(sortDirection)) ? "desc" : "asc";
        String prop = switch (sortBy == null ? "" : sortBy.trim().toLowerCase()) {
            case "id", "actionid" -> "id";
            case "material", "name" -> "name";
            case "materialcode", "code" -> "code";
            case "category", "mattype" -> "matType";
            case "plant" -> "plant";
            case "bucode", "bu" -> "buCode";
            case "department", "dept" -> "department";
            case "stockstatus" -> "stockStatus";
            case "batch" -> "batch";
            case "value", "valueatraise" -> "valueAtRaise";
            case "priority" -> "priority";
            case "riskscore", "score" -> "riskScore";
            case "targetdate" -> "targetDate";
            case "createddate", "createdat" -> "createdDate";
            case "closeddate" -> "closedDate";
            case "status" -> "status";
            case "stage" -> "stage";
            case "owner", "person" -> "person";
            case "function", "functionname" -> "functionName";
            case "exception" -> "exception";
            case "actiontype" -> "actionType";
            case "actionplan", "plan" -> "plan";
            case "daysleft", "escalation", "escalationlevel" -> "targetDate";
            case "closureremarks", "closure" -> "closure";
            case "agedays", "age" -> "ageDays";
            case "shelflifedays", "shelflife", "rsl" -> "shelfLifeDays";
            default -> "targetDate";
        };
        return "desc".equalsIgnoreCase(dir) ? Sort.by(prop).descending() : Sort.by(prop).ascending();
    }

    /** Actions the user may see (scope + active plants). */
    @Transactional(readOnly = true)
    public List<ActionItem> visible() {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();
        return repo.findAll().stream()
                .filter(a -> a.getPlant() == null || !inactive.contains(a.getPlant()))
                .filter(a -> allowed == null || (a.getPlant() != null && allowed.contains(a.getPlant())))
                .sorted(Comparator.comparing((ActionItem a) -> a.getTargetDate() == null ? LocalDate.MAX : a.getTargetDate()))
                .toList();
    }

    /** Exceptions awaiting ownership: flagged records with no open action, ranked by risk score. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> queue(String prio) {
        Set<String> open = repo.findOpenItemKeys();
        return inv.calculated(null).stream()
                .filter(x -> !x.realFlags().isEmpty() && !open.contains(x.itemKey()))
                .filter(x -> prio == null || "All".equalsIgnoreCase(prio) || prio.equalsIgnoreCase(x.prio()))
                .sorted(Comparator.comparingInt(CalcItem::score).reversed())
                .map(x -> {
                    String[] s = suggest(x);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("item", x); m.put("suggestedFunction", defaultFn(x)); m.put("suggestedType", s[0]); m.put("suggestedPlan", s[1]);
                    return m;
                }).toList();
    }

    public boolean canAct(ActionItem a, String kind) {
        AppUser u = current.require();
        Set<String> p = current.permissions(u);
        if (p.contains("action." + kind)) return true;
        return p.contains("action." + kind + ".own") &&
                ((u.getFunctionName() != null && u.getFunctionName().equals(a.getFunctionName())) || (u.getName() != null && u.getName().equals(a.getPerson())));
    }

    public ActionItem load(String id) {
        ActionItem a = repo.findById(id).orElseThrow(() -> new NotFoundException("Action " + id + " not found"));
        if (a.getPlant() != null && !current.inScope(a.getPlant())) throw new AccessDeniedException("Action is outside your data access");
        return a;
    }

    @Transactional
    public ActionItem create(ActionRequest r) {
        current.requirePerm("action.create");
        AppUser me = current.require();
        ActionItem a = new ActionItem();
        a.setId(String.format("ACT-%04d", repo.nextSeq()));
        a.setCreatedBy(me.getUsername());
        a.setCreatedAt(OffsetDateTime.now());
        if (r.inventoryId() != null) {
            InventoryItem it = inventory.findById(r.inventoryId()).orElseThrow(() -> new NotFoundException("Inventory record not found"));
            current.requireScope(it.getPlant());
            CalcItem x = calc.calc(it, settings.thresholds());
            if (!repo.findByItemKeyAndStageNot(x.itemKey(), "Closed").isEmpty())
                throw new IllegalStateException("This batch already has an open action");
            a.setInventoryId(it.getId());
            a.setItemKey(x.itemKey()); a.setBuCode(x.bu()); a.setPlant(x.plant()); a.setCode(x.code()); a.setName(x.name());
            a.setBatch(x.batch()); a.setMatType(x.matType()); a.setValueAtRaise(BigDecimal.valueOf(Math.round(x.value() * 100) / 100.0));
            a.setDepartment(it.getDepartment());
            a.setStockStatus(x.statuses().isEmpty() ? "Available" : String.join(", ", x.statuses()));
            a.setRiskScore(x.score());
            a.setAgeDays(x.age());
            a.setShelfLifeDays(x.rsl());
            if (r.exception() == null) { Thresholds t = settings.thresholds(); a.setException(x.realFlags().stream().map(f -> CalcService.flagLabel(f, t)).collect(Collectors.joining(", "))); }
        } else {
            a.setItemKey(""); a.setName(r.name() == null || r.name().isBlank() ? "General action" : r.name());
        }
        fill(a, r);
        a.setStatus("Closed".equalsIgnoreCase(a.getStage()) ? "CLOSED" : "Prioritized".equalsIgnoreCase(a.getStage()) ? "AWAITING_OWNER" : "OPEN");
        repo.save(a);
        audit.log("Action created", a.getId() + " Â· " + a.getName() + " Â· " + a.getFunctionName() + (a.getPerson() != null ? " â€“ " + a.getPerson() : ""), "action", a.getId(), null);
        log.info("Action created successfully: {}, actionId={}", a.getId(), a.getId());
        notifyActionAssignedAfterCommit(a, me);
        return a;
    }

    @Transactional
    public ActionItem update(String id, ActionRequest r) {
        ActionItem a = load(id);
        if (!canAct(a, "update")) throw new AccessDeniedException("You can update only actions owned by your function");
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) {
            throw new IllegalStateException("Closed actions cannot be edited â€” reopen first");
        }
        if (r.name() != null && (a.getItemKey() == null || a.getItemKey().isEmpty())) a.setName(r.name());
        fill(a, r);
        a.setStatus("Closed".equalsIgnoreCase(a.getStage()) ? "CLOSED" : "Prioritized".equalsIgnoreCase(a.getStage()) ? "AWAITING_OWNER" : "OPEN");
        audit.log("Action updated", a.getId() + " Â· " + a.getFunctionName() + (a.getPerson() != null ? " â€“ " + a.getPerson() : ""), "action", id, null);
        return a;
    }

    private void fill(ActionItem a, ActionRequest r) {
        if (r.exception() != null) a.setException(r.exception());
        a.setActionType(r.actionType());
        a.setPriority(r.priority() == null ? "P3" : r.priority());
        a.setFunctionName(r.functionName());
        a.setPerson(r.person() == null || r.person().isBlank() ? null : r.person().trim());
        a.setOwnerId(a.getPerson());
        a.setPlan(r.plan().trim());
        a.setTargetDate(r.targetDate());
        a.setRemarks(r.remarks());
        if ("In Action".equalsIgnoreCase(r.stage())) a.setStage("In Action");
        else a.setStage(a.getPerson() != null && a.getTargetDate() != null ? "Owned" : "Prioritized");
        if (a.getPerson() != null && a.getAssignedAt() == null) {
            a.setAssignedAt(OffsetDateTime.now());
            a.setAssignedBy(current.username().orElse("System"));
        }
    }

    @Transactional
    public ActionItem start(String id) {
        ActionItem a = load(id);
        if (!canAct(a, "update")) throw new AccessDeniedException("You don't have permission to change this action");
        if (!"Owned".equalsIgnoreCase(a.getStage()) && !"Prioritized".equalsIgnoreCase(a.getStage())) throw new IllegalStateException("Only owned actions can be started");
        a.setStage("In Action");
        a.setStatus("OPEN");
        audit.log("Action started", id, "action", id, null);
        return a;
    }

    @Transactional
    public ActionItem close(String id, CloseRequest r) {
        ActionItem a = load(id);
        if (!canAct(a, "close")) throw new AccessDeniedException("You can close only actions owned by your function");
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) throw new IllegalStateException("Action is already closed");
        a.setStage("Closed");
        a.setStatus("CLOSED");
        a.setClosedDate(r.closedDate());
        a.setClosedAt(OffsetDateTime.now());
        a.setClosure(r.outcome() + " â€” " + r.closure().trim());
        a.setClosedBy(current.require().getName());
        audit.log("Action closed", id + " Â· " + r.outcome(), "action", id, null);
        return a;
    }

    @Transactional
    public ActionItem reopen(String id) {
        ActionItem a = load(id);
        if (!canAct(a, "update")) throw new AccessDeniedException("You don't have permission to change this action");
        if (a.getItemKey() != null && !a.getItemKey().isEmpty() && repo.findByItemKeyAndStageNot(a.getItemKey(), "Closed").stream().anyMatch(o -> !o.getId().equals(id)))
            throw new IllegalStateException("Another open action exists for this batch");
        a.setStage("Owned");
        a.setStatus("OPEN");
        a.setClosedDate(null);
        a.setClosedAt(null);
        a.setClosure(null);
        a.setClosedBy(null);
        audit.log("Action reopened", id, "action", id, null);
        return a;
    }

    @Transactional
    public void delete(String id) {
        current.requirePerm("action.delete");
        ActionItem a = load(id);
        repo.delete(a);
        audit.log("Action deleted", id, "action", id, null);
    }

    public Map<String, Object> view(ActionItem a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId()); m.put("actionId", a.getId()); m.put("inventoryId", a.getInventoryId());
        m.put("itemKey", a.getItemKey()); m.put("bu", a.getBuCode()); m.put("buCode", a.getBuCode()); m.put("plant", a.getPlant());
        m.put("code", a.getCode()); m.put("materialCode", a.getCode()); m.put("name", a.getName()); m.put("material", a.getName());
        m.put("batch", a.getBatch());
        m.put("materialBatch", (a.getName() != null ? a.getName() : "") + (a.getBatch() != null && !a.getBatch().isBlank() ? " / " + a.getBatch() : ""));
        m.put("matType", a.getMatType()); m.put("category", a.getMatType());
        m.put("department", a.getDepartment()); m.put("stockStatus", a.getStockStatus());
        m.put("valueAtRaise", a.getValueAtRaise()); m.put("value", a.getValueAtRaise());
        m.put("exception", a.getException()); m.put("exceptionReasons", a.getException());
        m.put("actionType", a.getActionType());
        m.put("action", a.getActionPlan()); m.put("plan", a.getActionPlan()); m.put("actionPlan", a.getActionPlan());
        m.put("priority", a.getPriority()); m.put("riskScore", a.getRiskScore() != null ? a.getRiskScore() : 0);
        m.put("functionName", a.getFunctionName()); m.put("function", a.getFunctionName());
        m.put("person", a.getPerson()); m.put("owner", a.getPerson()); m.put("ownerId", a.getOwnerId()); m.put("personId", a.getPersonId());
        m.put("createdDate", a.getCreatedDate()); m.put("createdAt", a.getCreatedAt() != null ? a.getCreatedAt() : a.getUpdatedAt());
        m.put("targetDate", a.getTargetDate()); m.put("stage", a.getStage());
        String stat = a.getStatus() != null && !a.getStatus().isBlank() ? a.getStatus() : ("Closed".equalsIgnoreCase(a.getStage()) ? "CLOSED" : "OPEN");
        m.put("status", stat);
        m.put("remarks", a.getRemarks());
        m.put("closedDate", a.getClosedDate()); m.put("closedAt", a.getClosedAt());
        m.put("closure", a.getClosure()); m.put("closureRemarks", a.getClosureRemarks());
        m.put("closedBy", a.getClosedBy());
        m.put("assignedAt", a.getAssignedAt()); m.put("assignedBy", a.getAssignedBy());
        m.put("escalationStatus", a.getEscalationStatus());
        m.put("daysLeft", daysLeft(a)); m.put("overdue", overdue(a));
        int daysOd = (overdue(a) && a.getTargetDate() != null)
                ? (int) ChronoUnit.DAYS.between(a.getTargetDate(), LocalDate.now())
                : 0;
        m.put("daysOverdue", daysOd);
        m.put("escalation", !"Closed".equalsIgnoreCase(a.getStage()) && !"CLOSED".equalsIgnoreCase(a.getStatus())
                && (a.isEscalated() || (daysLeft(a) != null && daysLeft(a) < 0)));
        m.put("escalationLevel", escalation(a));
        m.put("canUpdate", canAct(a, "update")); m.put("canClose", canAct(a, "close"));
        return m;
    }

    public ActionDto toDto(ActionItem a) {
        boolean od = overdue(a);
        Integer dl = daysLeft(a);
        int daysOd = (od && a.getTargetDate() != null)
                ? (int) ChronoUnit.DAYS.between(a.getTargetDate(), LocalDate.now())
                : 0;
        String esc = escalation(a);
        String stat = a.getStatus();
        if (stat == null || stat.isBlank()) {
            stat = "Closed".equalsIgnoreCase(a.getStage()) ? "CLOSED" : "OPEN";
        }
        String matBatch = (a.getName() != null ? a.getName() : "") + (a.getBatch() != null && !a.getBatch().isBlank() ? " / " + a.getBatch() : "");
        String fn = a.getFunction() != null ? a.getFunction() : (a.getFunctionName() != null ? a.getFunctionName() : "");
        String plan = a.getActionPlan() != null ? a.getActionPlan() : (a.getPlan() != null ? a.getPlan() : "");
        String closureRemarks = a.getClosureRemarks() != null ? a.getClosureRemarks() : (a.getRemarks() != null ? a.getRemarks() : "");
        Boolean isEsc = !"Closed".equalsIgnoreCase(a.getStage()) && !"CLOSED".equalsIgnoreCase(a.getStatus())
                && (a.isEscalated() || (dl != null && dl < 0));

        return new ActionDto(
                a.getId(),
                a.getId(),
                a.getInventoryId(),
                a.getItemKey(),
                a.getName(),
                a.getName(),
                a.getCode(),
                a.getCode(),
                a.getMatType(),
                a.getMatType(),
                a.getPlant(),
                a.getBuCode(),
                a.getBuCode(),
                a.getDepartment(),
                a.getDepartment(),
                a.getStockStatus(),
                a.getBatch(),
                matBatch,
                a.getValueAtRaise(),
                a.getValueAtRaise(),
                a.getPriority(),
                a.getRiskScore() != null ? a.getRiskScore() : 0,
                a.getException(),
                a.getException(),
                a.getPerson(),
                a.getPerson(),
                a.getPersonId(),
                a.getOwnerId() != null ? a.getOwnerId() : a.getPerson(),
                fn,
                fn,
                a.getActionType(),
                plan,
                plan,
                plan,
                a.getRemarks(),
                a.getStage(),
                stat,
                a.getCreatedDate(),
                a.getCreatedAt() != null ? a.getCreatedAt() : a.getUpdatedAt(),
                a.getTargetDate(),
                dl,
                od,
                daysOd,
                isEsc,
                a.getEscalationStatus(),
                esc,
                a.getEscalatedBy(),
                a.getEscalatedAt(),
                a.getEscalationRemarks(),
                a.getAssignedAt(),
                a.getAssignedBy(),
                a.getClosedDate(),
                a.getClosedAt(),
                a.getClosedBy(),
                closureRemarks,
                a.getClosure(),
                a.getAgeDays(),
                a.getShelfLifeDays(),
                canAct(a, "update"),
                canAct(a, "close")
        );
    }

    private void notifyActionAssignedAfterCommit(ActionItem a, AppUser actor) {
        if (a == null) return;
        // A successfully created action always triggers Action Assigned (rule permitting),
        // even when Responsible Person is still null / stage is Prioritized (AWAITING_OWNER):
        // the configured fixed To/CC/BCC recipients are used in that case. Only a closed
        // action is not an "assigned" notification.
        if ("CLOSED".equalsIgnoreCase(str(a.getStatus())) || "Closed".equalsIgnoreCase(str(a.getStage()))) return;
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            final String actionId = str(a.getId());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        log.info("Action committed; triggering Action Assigned notification: actionId={}", actionId);
                        notifyActionAssigned(a, actor);
                    } catch (Exception e) {
                        log.warn("Action saved but action.assigned email trigger failed after commit for actionId={}: {}", actionId, e.getMessage());
                    }
                }
            });
            log.info("Action Assigned notification scheduled after commit: actionId={}", a.getId());
        } else {
            log.info("Action saved; triggering Action Assigned notification: actionId={}", a.getId());
            notifyActionAssigned(a, actor);
        }
    }

    /**
     * Action-assigned notification (reuses existing action.assigned rule).
     * Recipients/subject/body come from the selected rule; Responsible Person email is only
     * supplied as a template/recipient placeholder when resolved. Signature owner = creator.
     * Email failure must not fail the already-saved action.
     */
    private void notifyActionAssigned(ActionItem a, AppUser actor) {
        if (actionEmailService == null || a == null) return;
        try {
            Map<String, String> ctx = new java.util.LinkedHashMap<>();
            // Null responsible person must never render as null/undefined/Name in the email.
            String personDisplay = str(a.getPerson()).isBlank() ? "Not Assigned" : str(a.getPerson());
            ctx.put("actionId", str(a.getId()));
            ctx.put("action.id", str(a.getId()));
            ctx.put("action.actionId", str(a.getId()));
            ctx.put("action.inventoryId", a.getInventoryId() == null ? "" : String.valueOf(a.getInventoryId()));
            ctx.put("inventoryId", a.getInventoryId() == null ? "" : String.valueOf(a.getInventoryId()));
            ctx.put("action.plan", str(a.getPlan()));
            ctx.put("actionPlan", str(a.getPlan()));
            ctx.put("actionType", str(a.getActionType()));
            ctx.put("action.type", str(a.getActionType()));
            ctx.put("owner", personDisplay);
            ctx.put("person", personDisplay);
            ctx.put("responsiblePerson.name", personDisplay);
            ctx.put("ownerId", str(a.getOwnerId()));
            ctx.put("functionName", str(a.getFunctionName()));
            ctx.put("department", str(a.getDepartment()));
            ctx.put("materialCode", str(a.getCode()));
            ctx.put("materialName", str(a.getName()));
            ctx.put("batch", str(a.getBatch()));
            ctx.put("plant", str(a.getPlant()));
            ctx.put("targetDate", a.getTargetDate() == null ? "" : a.getTargetDate().toString());
            ctx.put("targetCompletionDate", a.getTargetDate() == null ? "" : a.getTargetDate().toString());
            ctx.put("action.material", str(a.getName()));
            ctx.put("action.materialName", str(a.getName()));
            ctx.put("material", str(a.getName()));
            ctx.put("action.materialCode", str(a.getCode()));
            ctx.put("action.batch", str(a.getBatch()));
            ctx.put("action.plant", str(a.getPlant()));
            ctx.put("action.value", a.getValueAtRaise() == null ? "" : a.getValueAtRaise().toPlainString());
            ctx.put("value", a.getValueAtRaise() == null ? "" : a.getValueAtRaise().toPlainString());
            ctx.put("action.exception", str(a.getException()));
            ctx.put("action.description", str(a.getException()));
            ctx.put("exception", str(a.getException()));
            ctx.put("action.actionType", str(a.getActionType()));
            ctx.put("action.priority", str(a.getPriority()));
            ctx.put("priority", str(a.getPriority()));
            ctx.put("action.responsibleFunction", str(a.getFunctionName()));
            ctx.put("action.functionName", str(a.getFunctionName()));
            ctx.put("action.function", str(a.getFunctionName()));
            ctx.put("action.responsiblePerson", personDisplay);
            ctx.put("action.person", personDisplay);
            ctx.put("responsiblePerson", personDisplay);
            ctx.put("responsiblePerson.name", personDisplay);
            ctx.put("action.actionPlan", str(a.getPlan()));
            ctx.put("action.plan", str(a.getPlan()));
            ctx.put("action.targetCompletionDate", a.getTargetDate() == null ? "" : a.getTargetDate().toString());
            ctx.put("action.targetDate", a.getTargetDate() == null ? "" : a.getTargetDate().toString());
            ctx.put("action.stage", str(a.getStage()));
            ctx.put("stage", str(a.getStage()));
            ctx.put("action.stageMessage", stageMessage(a.getStage()));
            ctx.put("stageMessage", stageMessage(a.getStage()));
            ctx.put("action.status", str(a.getStatus()));
            ctx.put("action.remarks", str(a.getRemarks()));
            ctx.put("remarks", str(a.getRemarks()));
            ctx.put("action.createdBy", str(a.getCreatedBy()));
            ctx.put("action.createdDate", a.getCreatedAt() == null ? "" : a.getCreatedAt().toString());
            ctx.put("action.createdAt", a.getCreatedAt() == null ? "" : a.getCreatedAt().toString());
            ctx.put("createdAt", a.getCreatedAt() == null ? "" : a.getCreatedAt().toString());
            ctx.put("createdDate", a.getCreatedAt() == null ? "" : a.getCreatedAt().toString());
            ctx.put("action.progress", str(a.getRemarks()));
            ctx.put("progress", str(a.getRemarks()));
            ctx.put("date", java.time.LocalDate.now().toString());

            String responsibleEmail = resolveResponsiblePersonEmail(a);
            if (!responsibleEmail.isBlank()) {
                ctx.put("responsiblePerson.email", responsibleEmail);
                ctx.put("owner.email", responsibleEmail);
                ctx.put("recipient.email", responsibleEmail);
            }

            // Signature owner (sender) context: action creator/current authenticated user.
            String creatorUsername = str(a.getCreatedBy()).isBlank() ? str(a.getAssignedBy()) : str(a.getCreatedBy());
            if (creatorUsername.isBlank() && actor != null) creatorUsername = str(actor.getUsername());
            if (!creatorUsername.isBlank()) {
                ctx.put("createdBy", creatorUsername);
                ctx.put("action.createdBy", creatorUsername);
                ctx.put("assignedBy", str(a.getAssignedBy()));
            }
            if (actor != null) {
                ctx.put("actor.username", str(actor.getUsername()));
                ctx.put("actor.name", str(actor.getName()));
                ctx.put("actor.designation", str(actor.getDesignation()));
                ctx.put("actor.phone", str(actor.getPhone()));
                ctx.put("actor.email", str(actor.getEmail()));
                // Keep business-user context separate from signature owner; signature resolver prefers actor/createdBy.
            }

            log.info("Action created: {}, Action Assigned rule lookup, queueing email: actionId={}, actionKey=action.assigned", a.getId(), a.getId());
            actionEmailService.triggerAction("action.assigned", ctx);
        } catch (Exception e) {
            // Never fail action creation/assignment because of notification issues.
            org.slf4j.LoggerFactory.getLogger(ActionService.class)
                    .warn("Action saved but action.assigned email trigger failed for actionId={}: {}", a.getId(), e.getMessage());
        }
    }

    /** Human-readable dynamic stage wording for the Action Assigned email (${action.stageMessage}). */
    private static String stageMessage(String stage) {
        String s = str(stage);
        if (s.isBlank()) return "Newly created action";
        return switch (s.toLowerCase(java.util.Locale.ROOT)) {
            case "prioritized" -> "Prioritized - awaiting owner assignment";
            case "owned" -> "Owned - responsible person assigned";
            case "in action", "in-action", "in_action" -> "In Action - corrective work in progress";
            case "escalated" -> "Escalated - requires immediate attention";
            case "closed" -> "Closed - action completed";
            default -> s + " - action created";
        };
    }

    private String resolveResponsiblePersonEmail(ActionItem a) {
        if (a == null || personRepo == null) return "";
        String personName = str(a.getPerson());
        if (personName.isBlank()) return "";
        return personRepo.findByNameIgnoreCase(personName)
                .map(ResponsiblePerson::getEmail)
                .map(ActionService::str)
                .orElse("");
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }

    // =========================================================================
    // Enhanced Action Management Operations
    // =========================================================================

    /** Assign owner to an inventory exception or existing action item (AWAITING_OWNER â†’ OPEN). */
    @Transactional
    public ActionDto assignOwner(AssignOwnerRequest r) {
        if (r == null) throw new IllegalArgumentException("Assignment request cannot be null");
        current.requirePerm("action.create");
        AppUser me = current.require();
        Long invId = r.inventoryId() != null ? r.inventoryId() : r.exceptionId();
        ActionItem a = null;

        if (invId != null) {
            InventoryItem it = inventory.findById(invId)
                    .orElseThrow(() -> new NotFoundException("Inventory record not found: " + invId));
            current.requireScope(it.getPlant());
            CalcItem x = calc.calc(it, settings.thresholds());

            List<ActionItem> open = repo.findByItemKeyAndStageNot(x.itemKey(), "Closed");
            if (!open.isEmpty()) {
                a = open.get(0);
            } else {
                a = new ActionItem();
                a.setId(String.format("ACT-%04d", repo.nextSeq()));
                a.setCreatedBy(me.getUsername());
                a.setCreatedAt(OffsetDateTime.now());
            }
            a.setInventoryId(it.getId());
            a.setItemKey(x.itemKey());
            a.setBuCode(x.bu());
            a.setPlant(x.plant());
            a.setCode(x.code());
            a.setName(x.name());
            a.setBatch(x.batch());
            a.setMatType(x.matType());
            a.setDepartment(it.getDepartment());
            a.setStockStatus(x.statuses().isEmpty() ? "Available" : String.join(", ", x.statuses()));
            a.setValueAtRaise(BigDecimal.valueOf(Math.round(x.value() * 100) / 100.0));
            a.setPriority(x.prio() != null ? x.prio() : "P3");
            a.setRiskScore(x.score());
            a.setAgeDays(x.age());
            a.setShelfLifeDays(x.rsl());
            if (a.getException() == null || a.getException().isBlank()) {
                Thresholds t = settings.thresholds();
                a.setException(x.realFlags().stream().map(f -> CalcService.flagLabel(f, t)).collect(Collectors.joining(", ")));
            }
        } else if (r.actionId() != null && !r.actionId().isBlank()) {
            a = load(r.actionId());
        } else {
            throw new IllegalArgumentException("Either inventoryId/exceptionId or actionId must be provided");
        }

        String ownerName = r.owner() != null && !r.owner().isBlank() ? r.owner().trim()
                : r.person() != null && !r.person().isBlank() ? r.person().trim()
                : r.ownerId() != null && !r.ownerId().isBlank() ? r.ownerId().trim()
                : null;
        if (ownerName != null) {
            a.setPerson(ownerName);
            a.setOwnerId(r.ownerId() != null && !r.ownerId().isBlank() ? r.ownerId().trim() : ownerName);
        }
        if (r.targetDate() != null) {
            a.setTargetDate(r.targetDate());
        }
        String planText = r.action() != null && !r.action().isBlank() ? r.action().trim()
                : r.plan() != null && !r.plan().isBlank() ? r.plan().trim()
                : r.recommendation() != null && !r.recommendation().isBlank() ? r.recommendation().trim()
                : a.getPlan();
        if (planText != null && !planText.isBlank()) {
            a.setPlan(planText);
        } else if (a.getPlan() == null || a.getPlan().isBlank()) {
            a.setPlan("Action assigned for resolution");
        }

        if (r.actionType() != null && !r.actionType().isBlank()) {
            a.setActionType(r.actionType().trim());
        } else if (a.getActionType() == null || a.getActionType().isBlank()) {
            a.setActionType("Other approved corrective action");
        }

        if (r.functionName() != null && !r.functionName().isBlank()) {
            a.setFunctionName(r.functionName().trim());
        } else if (a.getFunctionName() == null || a.getFunctionName().isBlank()) {
            a.setFunctionName("Stores");
        }

        if (r.remarks() != null) {
            a.setRemarks(r.remarks());
        }

        // Status moves from AWAITING_OWNER -> OPEN
        a.setStatus("OPEN");
        a.setStage("Owned");
        a.setAssignedAt(OffsetDateTime.now());
        a.setAssignedBy(me.getUsername());

        repo.save(a);
        audit.log("Action assigned", a.getId() + " Â· " + a.getName() + " assigned to " + a.getPerson(), "action", a.getId(), null);
        notifyActionAssignedAfterCommit(a, me);
        return toDto(a);
    }

    /** Update action (owner, target date, action plan, remarks). */
    @Transactional
    public ActionDto updateAction(String id, ActionUpdateRequest r) {
        ActionItem a = load(id);
        if (!canAct(a, "update")) throw new AccessDeniedException("You can update only actions owned by your function");
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) {
            throw new IllegalStateException("Closed actions cannot be edited â€” reopen first");
        }

        if (r != null) {
            if (r.owner() != null && !r.owner().isBlank()) {
                a.setPerson(r.owner().trim());
                a.setOwnerId(r.ownerId() != null && !r.ownerId().isBlank() ? r.ownerId().trim() : r.owner().trim());
            } else if (r.person() != null && !r.person().isBlank()) {
                a.setPerson(r.person().trim());
                a.setOwnerId(r.ownerId() != null && !r.ownerId().isBlank() ? r.ownerId().trim() : r.person().trim());
            }

            if (r.targetDate() != null) {
                a.setTargetDate(r.targetDate());
            }

            if (r.action() != null && !r.action().isBlank()) {
                String action = r.action().trim();
                a.setActionPlan(action);
                a.setPlan(action);
            } else if (r.plan() != null && !r.plan().isBlank()) {
                String plan = r.plan().trim();
                a.setActionPlan(plan);
                a.setPlan(plan);
            }

            if (r.remarks() != null) {
                a.setRemarks(r.remarks());
            }

            if (r.functionName() != null && !r.functionName().isBlank()) {
                a.setFunctionName(r.functionName().trim());
            }

            if (r.actionType() != null && !r.actionType().isBlank()) {
                a.setActionType(r.actionType().trim());
            }

            if (r.priority() != null && !r.priority().isBlank()) {
                a.setPriority(r.priority().trim());
            }
        }

        repo.save(a);
        audit.log("Action updated", a.getId() + " Â· " + a.getFunctionName() + (a.getPerson() != null ? " â€“ " + a.getPerson() : ""), "action", id, null);
        return toDto(a);
    }

    /** Complete action (closure remarks, closed by, closed timestamp, status = CLOSED). */
    @Transactional
    public ActionDto completeAction(String id, ActionCompleteRequest r) {
        return closeAction(id, r);
    }

    /** Close action setting stage = CLOSED, status = CLOSED, closedDate, closedBy, closureRemarks. */
    @Transactional
    public ActionDto closeAction(String id, ActionCompleteRequest r) {
        ActionItem a = load(id);
        if (!canAct(a, "close")) throw new AccessDeniedException("You can close only actions owned by your function");
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) {
            throw new IllegalStateException("Action is already closed");
        }

        a.setStage("Closed");
        a.setStatus("CLOSED");
        a.setClosedDate(r != null && r.closedDate() != null ? r.closedDate() : LocalDate.now());
        a.setClosedAt(OffsetDateTime.now());

        String closer = (r != null && r.closedBy() != null && !r.closedBy().isBlank())
                ? r.closedBy().trim()
                : (current.username().isPresent() ? current.require().getName() : "System");
        a.setClosedBy(closer);
        a.setUpdatedBy(closer);

        String remarks = r != null ? (r.closureRemarks() != null ? r.closureRemarks() : r.closure()) : "Action completed";
        String outcome = (r != null && r.outcome() != null && !r.outcome().isBlank()) ? r.outcome().trim() : "Completed";
        String fullClosure = (outcome != null && !outcome.isBlank() ? outcome + " â€” " : "") + (remarks != null ? remarks.trim() : "");
        a.setClosureRemarks(remarks != null ? remarks.trim() : outcome);
        a.setClosure(fullClosure);

        repo.save(a);
        audit.log("Action closed", id + " Â· " + outcome, "action", id, null);
        return toDto(a);
    }

    /** Create a new action with validations and lifecycle transitions. */
    @Transactional
    public ActionDto createAction(NewActionRequest r) {
        if (r == null) throw new IllegalArgumentException("Action request cannot be null");
        current.requirePerm("action.create");
        AppUser me = current.require();

        // 1. Validate required fields
        if (r.inventoryId() == null) {
            throw new IllegalArgumentException("Inventory item ID is required");
        }
        String planText = r.actionPlan() != null && !r.actionPlan().isBlank() ? r.actionPlan().trim()
                : r.plan() != null && !r.plan().isBlank() ? r.plan().trim() : null;
        if (planText == null || planText.isBlank()) {
            throw new IllegalArgumentException("Action plan is required");
        }
        String fn = r.function() != null && !r.function().isBlank() ? r.function().trim()
                : r.functionName() != null && !r.functionName().isBlank() ? r.functionName().trim() : null;
        if (fn == null || fn.isBlank()) {
            throw new IllegalArgumentException("Responsible function is required");
        }
        if (r.targetDate() == null) {
            throw new IllegalArgumentException("Target date is required");
        }

        // 2. Validate inventory item exists
        InventoryItem it = inventory.findById(r.inventoryId())
                .orElseThrow(() -> new NotFoundException("Inventory record not found: " + r.inventoryId()));
        current.requireScope(it.getPlant());
        CalcItem x = calc.calc(it, settings.thresholds());

        if (!repo.findByItemKeyAndStageNot(x.itemKey(), "Closed").isEmpty()) {
            throw new IllegalStateException("This batch already has an open action");
        }

        // 3. Validate function if functionRepo is available
        if (functionRepo != null) {
            final String functionForLookup = fn;
            boolean funcExists = functionRepo.findById(functionForLookup).isPresent()
                    || functionRepo.findAll().stream().anyMatch(f -> f.getName().equalsIgnoreCase(functionForLookup));
            if (!funcExists && functionRepo.count() > 0) {
                throw new IllegalArgumentException("Responsible function '" + functionForLookup + "' does not exist");
            }
        }

        // 4. Validate person if personId is provided
        String personName = r.person() != null && !r.person().isBlank() ? r.person().trim() : null;
        if (r.personId() != null) {
            if (personRepo != null) {
                ResponsiblePerson rp = personRepo.findById(r.personId())
                        .orElseThrow(() -> new NotFoundException("Responsible person not found with ID: " + r.personId()));
                personName = rp.getName();
                if (fn == null && rp.getFunctionName() != null) {
                    fn = rp.getFunctionName();
                }
            }
        }

        // 5. Construct action item
        ActionItem a = new ActionItem();
        a.setId(String.format("ACT-%04d", repo.nextSeq()));
        a.setCreatedBy(me.getUsername());
        a.setCreatedAt(OffsetDateTime.now());
        a.setInventoryId(it.getId());
        a.setItemKey(x.itemKey());
        a.setBuCode(x.bu());
        a.setPlant(x.plant());
        a.setCode(x.code());
        a.setName(x.name());
        a.setBatch(x.batch());
        a.setMatType(x.matType());
        a.setDepartment(it.getDepartment());
        a.setStockStatus(x.statuses().isEmpty() ? "Available" : String.join(", ", x.statuses()));
        a.setValueAtRaise(BigDecimal.valueOf(Math.round(x.value() * 100) / 100.0));

        // Priority calculation
        String prio = r.priority() != null && !r.priority().isBlank() ? r.priority().trim().toUpperCase() : x.prio();
        if (prio == null || prio.isBlank()) prio = "P3";
        if (!"P1".equals(prio) && !"P2".equals(prio) && !"P3".equals(prio)) {
            throw new IllegalArgumentException("Priority must be P1, P2 or P3");
        }
        a.setPriority(prio);
        a.setRiskScore(x.score());
        a.setAgeDays(x.age());
        a.setShelfLifeDays(x.rsl());

        // Exception
        if (r.exception() != null && !r.exception().isBlank()) {
            a.setException(r.exception().trim());
        } else {
            Thresholds t = settings.thresholds();
            a.setException(x.realFlags().stream().map(f -> CalcService.flagLabel(f, t)).collect(Collectors.joining(", ")));
        }

        // Action details
        a.setActionType(r.actionType() != null && !r.actionType().isBlank() ? r.actionType().trim() : "Other approved corrective action");
        a.setActionPlan(planText);
        a.setPlan(planText);
        a.setFunctionName(fn);
        a.setFunction(fn);
        a.setPersonId(r.personId());
        a.setPerson(personName);
        a.setOwnerId(personName);
        a.setTargetDate(r.targetDate());
        a.setRemarks(r.remarks());

        // Stage lifecycle: Prioritized -> Owned -> In Action -> Closed
        if ((personName != null || r.personId() != null) && a.getTargetDate() != null) {
            a.setStage("Owned");
            a.setStatus("OPEN");
            a.setAssignedAt(OffsetDateTime.now());
            a.setAssignedBy(me.getUsername());
        } else {
            a.setStage("Prioritized");
            a.setStatus("AWAITING_OWNER");
        }

        // Escalation handling
        if (Boolean.TRUE.equals(r.escalation())) {
            a.setEscalation(true);
            a.setEscalationStatus(r.escalationLevel() != null ? r.escalationLevel() : "ESCALATED");
            a.setEscalationLevel(r.escalationLevel());
            a.setEscalatedBy(me.getUsername());
            a.setEscalatedAt(OffsetDateTime.now());
        }

        repo.save(a);
        audit.log("Action created", a.getId() + " Â· " + a.getName() + " Â· " + a.getFunctionName() + (a.getPerson() != null ? " â€“ " + a.getPerson() : ""), "action", a.getId(), null);
        log.info("Action created successfully: {}, actionId={}", a.getId(), a.getId());
        notifyActionAssignedAfterCommit(a, me);
        return toDto(a);
    }

    /** Escalate action (escalation status, escalated by, escalated timestamp, remarks). */
    @Transactional
    public ActionDto escalateAction(String id, ActionEscalateRequest r) {
        ActionItem a = load(id);
        if (!canAct(a, "update")) throw new AccessDeniedException("You don't have permission to escalate this action");
        if ("Closed".equalsIgnoreCase(a.getStage()) || "CLOSED".equalsIgnoreCase(a.getStatus())) {
            throw new IllegalStateException("Cannot escalate a closed action");
        }

        String esc = (r != null && r.escalationStatus() != null && !r.escalationStatus().isBlank())
                ? r.escalationStatus().trim()
                : (r != null && r.escalationLevel() != null && !r.escalationLevel().isBlank())
                ? r.escalationLevel().trim()
                : "ESCALATED";

        a.setEscalationStatus(esc);
        a.setEscalatedBy(current.username().orElse("System"));
        a.setEscalatedAt(OffsetDateTime.now());
        if (r != null) {
            String rem = r.escalationRemarks() != null ? r.escalationRemarks() : r.remarks();
            if (rem != null && !rem.isBlank()) {
                a.setEscalationRemarks(rem.trim());
            }
        }

        repo.save(a);
        audit.log("Action escalated", id + " Â· " + esc, "action", id, null);
        return toDto(a);
    }

    /** Retrieve assigned/open actions with database-side filtering, pagination and sorting. */
    @Transactional(readOnly = true)
    public ActionPageDto findOpenActions(ActionFilterRequest req) {
        ActionFilterRequest safeReq = req != null ? req : new ActionFilterRequest(
                null, null, null, null, null, null, null, "OPEN", null, null, null, null, null, null, 0, 25, "targetDate", "asc"
        );
        return pagedActions(safeReq, "OPEN", null);
    }

    /** Retrieve closed actions with database-side filtering, pagination and sorting. */
    @Transactional(readOnly = true)
    public ActionPageDto findClosedActions(ActionFilterRequest req) {
        ActionFilterRequest safeReq = req != null ? req : new ActionFilterRequest(
                null, null, null, null, null, null, null, "CLOSED", "CLOSED", null, null, null, null, null, 0, 25, "closedDate", "desc"
        );
        return pagedActions(safeReq, "CLOSED", "CLOSED");
    }

    /** Retrieve register actions with database-side filtering, pagination and sorting. */
    @Transactional(readOnly = true)
    public ActionPageDto findRegisterActions(ActionFilterRequest req) {
        return pagedActions(req, req != null ? req.status() : null, req != null ? req.stage() : null);
    }

    /** Retrieve all actions (or filtered by status) with pagination and sorting. */
    @Transactional(readOnly = true)
    public ActionPageDto findAllActions(ActionFilterRequest req) {
        return pagedActions(req, req != null ? req.status() : null, req != null ? req.stage() : null);
    }

    private ActionPageDto pagedActions(ActionFilterRequest req, String forceStatus, String forceStage) {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();

        int p = req != null && req.page() != null && req.page() >= 0 ? req.page() : 0;
        int s = req != null && req.size() != null && req.size() > 0 ? Math.min(500, req.size()) : 25;
        Sort sort = resolveSort(req != null ? req.sortBy() : null, req != null ? req.sortDirection() : null);
        Pageable pageable = PageRequest.of(p, s, sort);

        String effStatus = (forceStatus != null && !forceStatus.isBlank()) ? forceStatus : (req != null ? req.status() : null);
        String effStage = (forceStage != null && !forceStage.isBlank()) ? forceStage : (req != null ? req.stage() : null);

        Specification<ActionItem> spec = ActionSpecification.filter(
                allowed,
                inactive,
                req != null ? req.bu() : null,
                req != null ? req.plant() : null,
                req != null ? req.department() : null,
                req != null ? req.category() : null,
                req != null ? req.stockStatus() : null,
                req != null ? req.priority() : null,
                req != null ? req.owner() : null,
                effStatus,
                effStage,
                req != null ? req.function() : null,
                req != null ? req.due() : null,
                req != null ? req.personId() : null,
                req != null ? req.escalationStatus() : null,
                req != null ? req.overdue() : null,
                req != null ? req.q() : null,
                req != null ? req.materialCode() : null,
                req != null ? req.batch() : null,
                req != null ? req.material() : null
        );

        Page<ActionItem> page = repo.findAll(spec, pageable);
        List<ActionDto> content = page.getContent().stream().map(this::toDto).toList();

        Specification<ActionItem> openSpec = ActionSpecification.filter(
                allowed, inactive, req != null ? req.bu() : null, req != null ? req.plant() : null,
                req != null ? req.department() : null, req != null ? req.category() : null, req != null ? req.stockStatus() : null,
                req != null ? req.priority() : null, req != null ? req.owner() : null, "OPEN", null,
                req != null ? req.function() : null, null, req != null ? req.personId() : null, null, null,
                req != null ? req.q() : null, req != null ? req.materialCode() : null, req != null ? req.batch() : null, req != null ? req.material() : null
        );
        Specification<ActionItem> overdueSpec = ActionSpecification.filter(
                allowed, inactive, req != null ? req.bu() : null, req != null ? req.plant() : null,
                req != null ? req.department() : null, req != null ? req.category() : null, req != null ? req.stockStatus() : null,
                req != null ? req.priority() : null, req != null ? req.owner() : null, "OPEN", null,
                req != null ? req.function() : null, "OVERDUE", req != null ? req.personId() : null, null, true,
                req != null ? req.q() : null, req != null ? req.materialCode() : null, req != null ? req.batch() : null, req != null ? req.material() : null
        );
        Specification<ActionItem> closedSpec = ActionSpecification.filter(
                allowed, inactive, req != null ? req.bu() : null, req != null ? req.plant() : null,
                req != null ? req.department() : null, req != null ? req.category() : null, req != null ? req.stockStatus() : null,
                req != null ? req.priority() : null, req != null ? req.owner() : null, "CLOSED", "CLOSED",
                req != null ? req.function() : null, null, req != null ? req.personId() : null, null, null,
                req != null ? req.q() : null, req != null ? req.materialCode() : null, req != null ? req.batch() : null, req != null ? req.material() : null
        );

        long openCount = repo.count(openSpec);
        long overdueCount = repo.count(overdueSpec);
        long closedCount = repo.count(closedSpec);

        return new ActionPageDto(content, p, s, page.getTotalElements(), page.getTotalPages(), openCount, overdueCount, closedCount);
    }

    /** Dynamic Action Pipeline counts respecting active filters. */
    @Transactional(readOnly = true)
    public ActionPipelineResponseDto pipelineCounts(ActionFilterRequest req) {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();

        String bu = req != null ? req.bu() : null;
        String plant = req != null ? req.plant() : null;
        String dept = req != null ? req.department() : null;
        String cat = req != null ? req.category() : null;
        String stockStatus = req != null ? req.stockStatus() : null;
        String prio = req != null ? req.priority() : null;
        String owner = req != null ? req.owner() : null;
        String fn = req != null ? req.function() : null;
        Long personId = req != null ? req.personId() : null;
        String q = req != null ? req.q() : null;
        String materialCode = req != null ? req.materialCode() : null;
        String batch = req != null ? req.batch() : null;
        String material = req != null ? req.material() : null;

        Specification<ActionItem> baseSpec = ActionSpecification.filter(
                allowed, inactive, bu, plant, dept, cat, stockStatus,
                prio, owner, null, null, fn, null, personId, null, null,
                q, materialCode, batch, material
        );

        LocalDate today = LocalDate.now();
        LocalDate due7End = today.plusDays(7);
        LocalDate firstOfMonth = today.withDayOfMonth(1);

        if (em != null) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
            Root<ActionItem> root = cq.from(ActionItem.class);
            Predicate where = baseSpec.toPredicate(root, cq, cb);
            if (where != null) {
                cq.where(where);
            }

            Expression<String> stgUp = cb.upper(root.get("stage"));
            Expression<String> statUp = cb.upper(root.get("status"));
            Predicate isClosedPred = cb.or(cb.equal(stgUp, "CLOSED"), cb.equal(statUp, "CLOSED"));
            Predicate isOpenPred = cb.and(cb.notEqual(stgUp, "CLOSED"), cb.notEqual(statUp, "CLOSED"));

            Predicate isPrioritizedPred = cb.and(
                    isOpenPred,
                    cb.or(
                            cb.equal(stgUp, "PRIORITIZED"),
                            cb.equal(stgUp, "AWAITING_OWNER"),
                            cb.equal(statUp, "AWAITING_OWNER"),
                            cb.and(
                                    cb.notEqual(stgUp, "OWNED"),
                                    cb.notEqual(stgUp, "IN_ACTION"),
                                    cb.notEqual(stgUp, "IN ACTION"),
                                    cb.isNull(root.get("person")),
                                    cb.isNull(root.get("personId"))
                            )
                    )
            );
            Predicate isOwnedPred = cb.and(
                    isOpenPred,
                    cb.or(
                            cb.equal(stgUp, "OWNED"),
                            cb.and(
                                    cb.notEqual(stgUp, "PRIORITIZED"),
                                    cb.notEqual(stgUp, "AWAITING_OWNER"),
                                    cb.notEqual(stgUp, "IN_ACTION"),
                                    cb.notEqual(stgUp, "IN ACTION"),
                                    cb.notEqual(statUp, "AWAITING_OWNER"),
                                    cb.or(cb.isNotNull(root.get("person")), cb.isNotNull(root.get("personId")))
                            )
                    )
            );
            Predicate isInActionPred = cb.and(
                    isOpenPred,
                    cb.or(cb.equal(stgUp, "IN_ACTION"), cb.equal(stgUp, "IN ACTION"))
            );
            Predicate isDue7Pred = cb.and(
                    isOpenPred,
                    cb.isNotNull(root.get("targetDate")),
                    cb.greaterThanOrEqualTo(root.get("targetDate"), today),
                    cb.lessThanOrEqualTo(root.get("targetDate"), due7End)
            );
            Predicate isOverduePred = cb.and(
                    isOpenPred,
                    cb.isNotNull(root.get("targetDate")),
                    cb.lessThan(root.get("targetDate"), today)
            );
            Predicate isClosedMtdPred = cb.and(
                    isClosedPred,
                    cb.isNotNull(root.get("closedDate")),
                    cb.greaterThanOrEqualTo(root.get("closedDate"), firstOfMonth),
                    cb.lessThanOrEqualTo(root.get("closedDate"), today)
            );

            cq.multiselect(
                    sumCase(cb, isPrioritizedPred),
                    sumCase(cb, isOwnedPred),
                    sumCase(cb, isInActionPred),
                    sumCase(cb, isClosedPred),
                    sumCase(cb, isOpenPred),
                    sumCase(cb, isDue7Pred),
                    sumCase(cb, isOverduePred),
                    sumCase(cb, isClosedMtdPred)
            );

            Object[] row = em.createQuery(cq).getSingleResult();
            long closedMtdVal = toLong(row[7]);
            return new ActionPipelineResponseDto(
                    toLong(row[0]),
                    toLong(row[1]),
                    toLong(row[2]),
                    toLong(row[3]),
                    toLong(row[4]),
                    toLong(row[5]),
                    toLong(row[6]),
                    closedMtdVal,
                    closedMtdVal
            );
        }

        List<ActionItem> allMatches = repo.findAll(baseSpec);

        long prioritized = 0;
        long owned = 0;
        long inAction = 0;
        long closed = 0;
        long open = 0;
        long dueWithin7Days = 0;
        long overdue = 0;
        long closedMtd = 0;

        for (ActionItem a : allMatches) {
            String stg = a.getStage() != null ? a.getStage().trim().toUpperCase() : "";
            String stat = a.getStatus() != null ? a.getStatus().trim().toUpperCase() : "";
            boolean isClosed = "CLOSED".equals(stg) || "CLOSED".equals(stat);

            if (isClosed) {
                closed++;
                LocalDate cd = a.getClosedDate();
                if (cd != null && !cd.isBefore(firstOfMonth) && !cd.isAfter(today)) {
                    closedMtd++;
                }
            } else {
                open++;
                if ("PRIORITIZED".equals(stg) || "AWAITING_OWNER".equals(stg) || "AWAITING_OWNER".equals(stat)) {
                    prioritized++;
                } else if ("OWNED".equals(stg)) {
                    owned++;
                } else if ("IN_ACTION".equals(stg) || "IN ACTION".equals(stg)) {
                    inAction++;
                } else {
                    if (a.getPerson() == null && a.getPersonId() == null) {
                        prioritized++;
                    } else {
                        owned++;
                    }
                }

                LocalDate td = a.getTargetDate();
                if (td != null) {
                    if (td.isBefore(today)) {
                        overdue++;
                    } else if (!td.isAfter(due7End)) {
                        dueWithin7Days++;
                    }
                }
            }
        }

        return new ActionPipelineResponseDto(
                prioritized,
                owned,
                inAction,
                closed,
                open,
                dueWithin7Days,
                overdue,
                closedMtd,
                closedMtd
        );
    }

    /** Group action records by responsible function. Returns [] if no matching records. */
    @Transactional(readOnly = true)
    public List<OwnershipFunctionSummaryDto> ownershipByFunction(ActionFilterRequest req) {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();

        String bu = req != null ? req.bu() : null;
        String plant = req != null ? req.plant() : null;
        String dept = req != null ? req.department() : null;
        String cat = req != null ? req.category() : null;
        String stockStatus = req != null ? req.stockStatus() : null;
        String prio = req != null ? req.priority() : null;
        String owner = req != null ? req.owner() : null;
        String fn = req != null ? req.function() : null;
        Long personId = req != null ? req.personId() : null;
        String q = req != null ? req.q() : null;
        String materialCode = req != null ? req.materialCode() : null;
        String batch = req != null ? req.batch() : null;
        String material = req != null ? req.material() : null;

        Specification<ActionItem> spec = ActionSpecification.filter(
                allowed, inactive, bu, plant, dept, cat, stockStatus,
                prio, owner, null, null, fn, null, personId, null, null,
                q, materialCode, batch, material
        );

        LocalDate today = LocalDate.now();

        if (em != null) {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<Object[]> cq = cb.createQuery(Object[].class);
            Root<ActionItem> root = cq.from(ActionItem.class);
            Predicate where = spec.toPredicate(root, cq, cb);
            if (where != null) {
                cq.where(where);
            }

            Expression<String> fnExpr = cb.coalesce(root.get("functionName"), "Stores");
            Expression<String> stgUp = cb.upper(root.get("stage"));
            Expression<String> statUp = cb.upper(root.get("status"));
            Predicate isClosedPred = cb.or(cb.equal(stgUp, "CLOSED"), cb.equal(statUp, "CLOSED"));
            Predicate isOpenPred = cb.and(cb.notEqual(stgUp, "CLOSED"), cb.notEqual(statUp, "CLOSED"));
            Predicate isOverduePred = cb.and(
                    isOpenPred,
                    cb.isNotNull(root.get("targetDate")),
                    cb.lessThan(root.get("targetDate"), today)
            );

            cq.multiselect(
                    fnExpr,
                    sumCase(cb, isOpenPred),
                    sumCase(cb, isOverduePred),
                    sumCase(cb, isClosedPred),
                    cb.count(root)
            );
            cq.groupBy(fnExpr);
            cq.orderBy(cb.desc(cb.count(root)));

            List<Object[]> rows = em.createQuery(cq).getResultList();
            if (rows.isEmpty()) {
                return Collections.emptyList();
            }
            List<OwnershipFunctionSummaryDto> dbResult = new ArrayList<>(rows.size());
            for (Object[] r : rows) {
                String fnLabel = r[0] != null && !String.valueOf(r[0]).isBlank() ? String.valueOf(r[0]).trim() : "Stores";
                dbResult.add(new OwnershipFunctionSummaryDto(fnLabel, toLong(r[1]), toLong(r[2]), toLong(r[3]), toLong(r[4])));
            }
            return dbResult;
        }

        List<ActionItem> matches = repo.findAll(spec);
        if (matches.isEmpty()) {
            return Collections.emptyList();
        }

        Map<String, long[]> fnCounts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

        for (ActionItem a : matches) {
            String fName = a.getFunction() != null && !a.getFunction().isBlank() ? a.getFunction().trim()
                    : a.getFunctionName() != null && !a.getFunctionName().isBlank() ? a.getFunctionName().trim() : "Stores";
            long[] counts = fnCounts.computeIfAbsent(fName, k -> new long[4]);
            counts[3]++; // total

            String stg = a.getStage() != null ? a.getStage().trim().toUpperCase() : "";
            String stat = a.getStatus() != null ? a.getStatus().trim().toUpperCase() : "";
            boolean isClosed = "CLOSED".equals(stg) || "CLOSED".equals(stat);

            if (isClosed) {
                counts[2]++; // closed
            } else {
                counts[0]++; // open
                if (a.getTargetDate() != null && a.getTargetDate().isBefore(today)) {
                    counts[1]++; // overdue
                }
            }
        }

        List<OwnershipFunctionSummaryDto> result = new ArrayList<>();
        for (Map.Entry<String, long[]> entry : fnCounts.entrySet()) {
            long[] c = entry.getValue();
            result.add(new OwnershipFunctionSummaryDto(entry.getKey(), c[0], c[1], c[2], c[3]));
        }

        result.sort((o1, o2) -> Long.compare(o2.total(), o1.total()));
        return result;
    }

    /** Retrieve closed actions matching filter for export. */
    @Transactional(readOnly = true)
    public List<ActionItem> findClosedActionsForExport(ActionFilterRequest req) {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();

        Sort sort = resolveSort(req != null ? req.sortBy() : "closedDate", req != null ? req.sortDirection() : "desc");
        Specification<ActionItem> spec = ActionSpecification.filter(
                allowed,
                inactive,
                req != null ? req.bu() : null,
                req != null ? req.plant() : null,
                req != null ? req.department() : null,
                req != null ? req.category() : null,
                req != null ? req.stockStatus() : null,
                req != null ? req.priority() : null,
                req != null ? req.owner() : null,
                "CLOSED",
                "CLOSED",
                req != null ? req.function() : null,
                req != null ? req.due() : null,
                req != null ? req.personId() : null,
                req != null ? req.escalationStatus() : null,
                req != null ? req.overdue() : null,
                req != null ? req.q() : null,
                req != null ? req.materialCode() : null,
                req != null ? req.batch() : null,
                req != null ? req.material() : null
        );

        return repo.findAll(spec, sort);
    }

    /** Priority-wise exception queue (All, P1, P2, P3) awaiting owner assignment. */
    @Transactional(readOnly = true)
    public ActionExceptionPageDto getExceptions(
            InventoryService.Filter f,
            String priority,
            int page,
            int size,
            String sortBy,
            String sortDirection) {

        Set<String> open = repo.findOpenItemKeys();

        Thresholds t = settings.thresholds();
        List<CalcItem> calculated = inv.calculated(f);

        // Filter for unowned exceptions
        List<CalcItem> unownedExceptions = calculated.stream()
                .filter(x -> !x.realFlags().isEmpty() && !open.contains(x.itemKey()))
                .toList();

        long totalCount = unownedExceptions.size();
        long p1Count = unownedExceptions.stream().filter(x -> "P1".equals(x.prio())).count();
        long p2Count = unownedExceptions.stream().filter(x -> "P2".equals(x.prio())).count();
        long p3Count = unownedExceptions.stream().filter(x -> "P3".equals(x.prio())).count();

        // Priority filter
        List<CalcItem> filtered = unownedExceptions;
        if (priority != null && !priority.isBlank() && !"All".equalsIgnoreCase(priority)) {
            filtered = unownedExceptions.stream().filter(x -> priority.equalsIgnoreCase(x.prio())).toList();
        }

        // Sorting
        Comparator<CalcItem> comparator = resolveCalcItemSort(sortBy, sortDirection);
        List<CalcItem> sorted = filtered.stream().sorted(comparator).toList();

        int p = Math.max(0, page);
        int s = size > 0 ? Math.min(500, size) : 25;
        int fromIndex = Math.min(p * s, sorted.size());
        int toIndex = Math.min(fromIndex + s, sorted.size());
        List<CalcItem> pageItems = sorted.subList(fromIndex, toIndex);

        List<ActionExceptionItemDto> content = pageItems.stream().map(x -> {
            String[] sug = suggest(x);
            List<String> reasons = x.realFlags().stream().map(fl -> CalcService.flagLabel(fl, t)).toList();
            return new ActionExceptionItemDto(
                    x.id(),
                    x.id(),
                    x.name(),
                    x.name(),
                    x.code(),
                    x.code(),
                    x.matType(),
                    x.matType(),
                    x.plant(),
                    x.bu(),
                    x.bu(),
                    x.dept(),
                    x.dept(),
                    x.statuses().isEmpty() ? "Available" : String.join(", ", x.statuses()),
                    x.batch(),
                    x.value(),
                    x.value(),
                    x.prio(),
                    x.score(),
                    reasons,
                    String.join(", ", reasons),
                    x.age(),
                    x.age(),
                    x.rsl(),
                    x.rsl(),
                    "AWAITING_OWNER",
                    defaultFn(x),
                    sug[0],
                    sug[1],
                    defaultFn(x)
            );
        }).toList();

        int totalPages = s == 0 ? 0 : (int) Math.ceil((double) filtered.size() / s);
        return new ActionExceptionPageDto(content, p, s, filtered.size(), totalPages, totalCount, p1Count, p2Count, p3Count);
    }

    private Comparator<CalcItem> resolveCalcItemSort(String sortBy, String sortDirection) {
        boolean asc = "asc".equalsIgnoreCase(sortDirection);
        Comparator<CalcItem> comp = switch (sortBy == null ? "" : sortBy.trim().toLowerCase()) {
            case "value", "inventoryvalue" -> Comparator.comparingDouble(CalcItem::value);
            case "age", "agedays" -> Comparator.comparing(x -> x.age() == null ? 0 : x.age());
            case "shelflife", "shelfliferemaining", "rsl" -> Comparator.comparing(x -> x.rsl() == null ? Integer.MAX_VALUE : x.rsl());
            case "material", "name" -> Comparator.comparing(x -> x.name() == null ? "" : x.name().toLowerCase());
            case "code", "materialcode" -> Comparator.comparing(x -> x.code() == null ? "" : x.code().toLowerCase());
            case "plant" -> Comparator.comparing(x -> x.plant() == null ? "" : x.plant().toLowerCase());
            case "batch" -> Comparator.comparing(x -> x.batch() == null ? "" : x.batch().toLowerCase());
            case "category", "mattype" -> Comparator.comparing(x -> x.matType() == null ? "" : x.matType().toLowerCase());
            case "priority", "prio" -> Comparator.comparing(x -> x.prio() == null ? "P9" : x.prio());
            default -> Comparator.comparingInt(CalcItem::score);
        };
        if (!asc && (sortBy == null || "score".equalsIgnoreCase(sortBy) || "riskscore".equalsIgnoreCase(sortBy))) {
            return comp.reversed();
        }
        return asc ? comp : comp.reversed();
    }

    /** Summary counts for Action Management dashboard. */
    @Transactional(readOnly = true)
    public ActionDashboardCountsDto getDashboardCounts(InventoryService.Filter f) {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();

        String bu = (f == null || InventoryService.Filter.all(f.bu())) ? null : f.bu().trim();
        String plant = (f == null || InventoryService.Filter.all(f.plant())) ? null : f.plant().trim();

        // 1. Unowned inventory exceptions â€” computed from the shared calculated cache.
        List<CalcItem> calculated = inv.calculated(f);
        Set<String> openKeys = repo.findOpenItemKeys();
        List<CalcItem> unowned = calculated.stream()
                .filter(x -> !x.realFlags().isEmpty() && !openKeys.contains(x.itemKey()))
                .toList();
        long p1Count = unowned.stream().filter(x -> "P1".equals(x.prio())).count();
        long p2Count = unowned.stream().filter(x -> "P2".equals(x.prio())).count();
        long p3Count = unowned.stream().filter(x -> "P3".equals(x.prio())).count();

        // 2. Prioritized/Awaiting owner action items
        Specification<ActionItem> awaitingSpec = ActionSpecification.filter(
                allowed, inactive, bu, plant, null, null, null, null, null, "AWAITING_OWNER", null, null, null, null, null, null
        );
        long prioritizedActions = repo.count(awaitingSpec);
        long awaitingOwner = unowned.size() + prioritizedActions;

        // 3. Open, Overdue, Escalated, Closed this month
        Specification<ActionItem> openSpec = ActionSpecification.filter(
                allowed, inactive, bu, plant, null, null, null, null, null, "OPEN", null, null, null, null, null, null
        );
        long openActions = repo.count(openSpec);

        Specification<ActionItem> overdueSpec = ActionSpecification.filter(
                allowed, inactive, bu, plant, null, null, null, null, null, "OPEN", null, true, null, null, null, null
        );
        long overdueActions = repo.count(overdueSpec);

        Specification<ActionItem> escSpec = ActionSpecification.filter(
                allowed, inactive, bu, plant, null, null, null, null, null, "OPEN", "ESCALATED", null, null, null, null, null
        );
        long escalatedActions = repo.count(escSpec);

        // Month-to-date closed
        LocalDate now = LocalDate.now();
        LocalDate firstOfMonth = now.withDayOfMonth(1);
        LocalDate firstOfNextMonth = firstOfMonth.plusMonths(1);

        Specification<ActionItem> allClosedSpec = ActionSpecification.filter(
                allowed, inactive, bu, plant, null, null, null, null, null, "CLOSED", null, null, null, null, null, null
        );
        List<ActionItem> closedList = repo.findAll(allClosedSpec);
        long closedThisMonth = closedList.stream()
                .filter(a -> a.getClosedDate() != null && !a.getClosedDate().isBefore(firstOfMonth) && a.getClosedDate().isBefore(firstOfNextMonth))
                .count();

        long totalClosed = closedList.size();
        long totalActions = openActions + totalClosed;
        double closureRate = totalActions == 0 ? 0.0 : (totalClosed * 100.0) / totalActions;
        long closureRateRounded = Math.round(closureRate);

        return new ActionDashboardCountsDto(
                awaitingOwner,
                awaitingOwner,
                p1Count,
                p1Count,
                p2Count,
                p2Count,
                p3Count,
                p3Count,
                openActions,
                openActions,
                overdueActions,
                overdueActions,
                escalatedActions,
                escalatedActions,
                closedThisMonth,
                closedThisMonth,
                totalClosed,
                totalClosed,
                totalActions,
                closureRate,
                closureRateRounded
        );
    }

    private static Expression<Long> sumCase(CriteriaBuilder cb, Predicate cond) {
        return cb.sum(cb.<Long>selectCase().when(cond, 1L).otherwise(0L));
    }

    private static long toLong(Object val) {
        return val instanceof Number n ? n.longValue() : 0L;
    }

    /** Retrieve actions matching filter for export. */
    @Transactional(readOnly = true)
    public List<ActionItem> findActionsForExport(ActionFilterRequest req) {
        Set<String> allowed = current.allowedPlants();
        Set<String> inactive = current.inactivePlants();

        Sort sort = resolveSort(req != null ? req.sortBy() : null, req != null ? req.sortDirection() : null);
        Specification<ActionItem> spec = ActionSpecification.filter(
                allowed,
                inactive,
                req != null ? req.bu() : null,
                req != null ? req.plant() : null,
                req != null ? req.department() : null,
                req != null ? req.category() : null,
                req != null ? req.stockStatus() : null,
                req != null ? req.priority() : null,
                req != null ? req.owner() : null,
                req != null ? req.status() : null,
                req != null ? req.stage() : null,
                req != null ? req.function() : null,
                req != null ? req.due() : null,
                req != null ? req.personId() : null,
                req != null ? req.escalationStatus() : null,
                req != null ? req.overdue() : null,
                req != null ? req.q() : null,
                req != null ? req.materialCode() : null,
                req != null ? req.batch() : null,
                req != null ? req.material() : null
        );

        return repo.findAll(spec, sort);
    }
}
