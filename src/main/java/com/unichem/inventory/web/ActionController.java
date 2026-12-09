package com.unichem.inventory.web;

import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.service.ActionService;
import com.unichem.inventory.service.AnalyticsService;
import com.unichem.inventory.service.ExportService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping({"/api/actions", "/api/ownership-action-closure"})
public class ActionController {
    private final ActionService actions;
    private final ExportService export;
    private final AnalyticsService analytics;

    @Autowired
    public ActionController(
            ActionService actions,
            ExportService export,
            @Autowired(required = false) AnalyticsService analytics) {
        this.actions = actions;
        this.export = export;
        this.analytics = analytics;
    }

    public ActionController(ActionService actions, ExportService export) {
        this(actions, export, null);
    }

    private static String pick(String primary, String alias) {
        return (primary != null && !primary.isBlank()) ? primary : alias;
    }

    private static LocalDate parseDate(Object obj) {
        if (obj == null) return null;
        if (obj instanceof LocalDate ld) return ld;
        if (obj instanceof List<?> list && list.size() >= 3) {
            return LocalDate.of(
                    ((Number) list.get(0)).intValue(),
                    ((Number) list.get(1)).intValue(),
                    ((Number) list.get(2)).intValue()
            );
        }
        String s = obj.toString().trim();
        if (s.startsWith("[") && s.endsWith("]")) {
            String[] parts = s.substring(1, s.length() - 1).split(",");
            if (parts.length >= 3) {
                return LocalDate.of(
                        Integer.parseInt(parts[0].trim()),
                        Integer.parseInt(parts[1].trim()),
                        Integer.parseInt(parts[2].trim())
                );
            }
        }
        return LocalDate.parse(s);
    }

    /**
     * Retrieve actions: paginated ActionPageDto if page/size/status/filters requested,
     * otherwise backward-compatible List<Map<String, Object>>.
     */
    @GetMapping
    @PreAuthorize("hasAuthority('view.actions')")
    public Object list(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String actionStatus,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String escalationStatus,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String sortBy,
            @RequestParam(required = false) String sortDirection,
            @RequestParam(required = false) Boolean paged) {

        if (page != null || size != null || Boolean.TRUE.equals(paged) || actionStatus != null) {
            ActionFilterRequest req = new ActionFilterRequest(
                    bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                    pick(prio, priority), pick(owner, person), actionStatus, escalationStatus, overdue,
                    pick(q, search), pick(materialCode, code), batch, pick(material, name),
                    page != null ? page : 0, size != null ? size : 25,
                    sortBy != null ? sortBy : "targetDate", sortDirection != null ? sortDirection : "asc"
            );
            return ResponseEntity.ok(actions.findAllActions(req));
        }

        return actions.visible().stream().map(actions::view).toList();
    }

    /** Retrieve assigned / open actions (status = OPEN) with server-side filtering, sorting and pagination. */
    @GetMapping({"/open", "/assigned"})
    @PreAuthorize("hasAuthority('view.actions')")
    public ResponseEntity<ActionPageDto> openActions(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String escalationStatus,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "targetDate") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDirection) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), "OPEN", escalationStatus, overdue,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), page, size, sortBy, sortDirection
        );
        return ResponseEntity.ok(actions.findOpenActions(req));
    }

    /** Retrieve closed actions (status = CLOSED) with server-side filtering, sorting and pagination. */
    @GetMapping({"/closed", "/history"})
    @PreAuthorize("hasAuthority('view.actions')")
    public ResponseEntity<ActionPageDto> closedActions(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) String due,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "closedDate") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), "CLOSED", "CLOSED",
                pick(function, fn), due, personId, null, null,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), page, size, sortBy, sortDirection
        );
        return ResponseEntity.ok(actions.findClosedActions(req));
    }

    /** Retrieve paginated Action Register supporting stage, function, due and global filters. */
    @GetMapping("/register")
    @PreAuthorize("hasAuthority('view.actions')")
    public ResponseEntity<ActionPageDto> register(
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) String due,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "targetDate") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDirection) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), null, stage,
                pick(function, fn), due, personId, null, null,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), page, size, sortBy, sortDirection
        );
        return ResponseEntity.ok(actions.findRegisterActions(req));
    }

    /** Dynamic Action Pipeline counts respecting active filters. */
    @GetMapping({"/pipeline", "/pipeline/counts"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<ActionPipelineResponseDto> pipeline(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), null, null,
                pick(function, fn), null, personId, null, null,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), 0, 25, "targetDate", "asc"
        );
        return ResponseEntity.ok(actions.pipelineCounts(req));
    }

    /** Priority-wise exception queue (All, P1, P2, P3) awaiting owner assignment. */
    @GetMapping({"/exceptions", "/priority"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<ActionExceptionPageDto> exceptions(
            @RequestParam(required = false, defaultValue = "All") String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String loc,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Double minValue,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(defaultValue = "score") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection) {
        String effPrio = (priority != null && !priority.isBlank()) ? priority : prio;
        return ResponseEntity.ok(actions.getExceptions(
                InventoryController.filter(
                        bu, plant, pick(cat, category), pick(status, stockStatus),
                        pick(dept, department), loc, pick(q, search), minValue, from, to
                ),
                effPrio, page, size, sortBy, sortDirection
        ));
    }

    /** Exceptions awaiting ownership: list or paged. */
    @GetMapping("/queue")
    @PreAuthorize("hasAuthority('view.actions')")
    public Object queue(
            @RequestParam(defaultValue = "All") String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(defaultValue = "score") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection) {
        String effPrio = (priority != null && !priority.isBlank()) ? priority : prio;
        if (page != null || size != null) {
            return ResponseEntity.ok(actions.getExceptions(
                    InventoryController.filter(bu, plant, pick(cat, category), pick(status, stockStatus), pick(dept, department), null, pick(q, search), null),
                    effPrio, page != null ? page : 0, size != null ? size : 25, sortBy, sortDirection
            ));
        }
        return actions.queue(effPrio);
    }

    /** Summary counts for Action Management dashboard. */
    @GetMapping({"/counts", "/dashboard/counts"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<ActionDashboardCountsDto> counts(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String loc,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Double minValue,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return ResponseEntity.ok(actions.getDashboardCounts(
                InventoryController.filter(
                        bu, plant, pick(cat, category), pick(status, stockStatus),
                        pick(dept, department), loc, pick(q, search), minValue, from, to
                )
        ));
    }

    @GetMapping({"/dashboard", "/summary"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<OwnershipActionClosureDashboardDto> dashboard(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String loc,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Double minValue,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok(analytics.ownershipActionClosureDashboard(
                InventoryController.filter(bu, plant, cat, status, dept, loc, q, minValue, from, to),
                limit
        ));
    }

    /** Group action records by responsible function, respecting active filters. Returns [] if none exist. */
    @GetMapping({"/ownership-by-function", "/by-function"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<List<OwnershipFunctionSummaryDto>> ownershipByFunction(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), null, null,
                pick(function, fn), null, personId, null, null,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), 0, 25, "targetDate", "asc"
        );
        return ResponseEntity.ok(actions.ownershipByFunction(req));
    }

    @GetMapping({"/upcoming", "/upcoming-actions"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<List<UpcomingActionDto>> upcomingActions(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) Integer limit) {
        return ResponseEntity.ok(analytics.ownershipActionClosureDashboard(
                InventoryController.filter(bu, plant, null, null, null, null, null, null, null, null),
                limit
        ).upcomingActions());
    }

    /** Assign owner to an inventory exception or action item (AWAITING_OWNER → OPEN). */
    @PostMapping("/assign")
    @PreAuthorize("hasAnyAuthority('action.create','action.update')")
    public ResponseEntity<ActionDto> assignOwner(@RequestBody AssignOwnerRequest r) {
        return ResponseEntity.ok(actions.assignOwner(r));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('action.create')")
    public Object create(@RequestBody Map<String, Object> body) {
        // If NewActionRequest format is sent (inventoryId + actionPlan/function/personId/escalation)
        if (body.containsKey("personId") || body.containsKey("actionPlan") || body.containsKey("function") || body.containsKey("escalation")) {
            Long invId = body.get("inventoryId") != null ? Long.valueOf(body.get("inventoryId").toString()) : null;
            Long personId = body.get("personId") != null ? Long.valueOf(body.get("personId").toString()) : null;
            LocalDate td = parseDate(body.get("targetDate"));
            Boolean esc = body.get("escalation") != null ? Boolean.valueOf(body.get("escalation").toString()) : Boolean.FALSE;
            NewActionRequest newReq = new NewActionRequest(
                    invId,
                    body.get("priority") != null ? body.get("priority").toString() : null,
                    body.get("exception") != null ? body.get("exception").toString() : null,
                    body.get("actionType") != null ? body.get("actionType").toString() : null,
                    body.get("actionPlan") != null ? body.get("actionPlan").toString() : null,
                    body.get("plan") != null ? body.get("plan").toString() : null,
                    body.get("function") != null ? body.get("function").toString() : null,
                    body.get("functionName") != null ? body.get("functionName").toString() : null,
                    personId,
                    body.get("person") != null ? body.get("person").toString() : null,
                    td,
                    esc,
                    body.get("escalationLevel") != null ? body.get("escalationLevel").toString() : null,
                    body.get("remarks") != null ? body.get("remarks").toString() : null
            );
            return actions.createAction(newReq);
        }

        // If AssignOwnerRequest format is sent
        if (body.containsKey("ownerId") || (body.containsKey("owner") && !body.containsKey("actionType"))) {
            Long invId = body.get("inventoryId") != null ? Long.valueOf(body.get("inventoryId").toString())
                    : body.get("exceptionId") != null ? Long.valueOf(body.get("exceptionId").toString()) : null;
            LocalDate td = parseDate(body.get("targetDate"));
            AssignOwnerRequest assignReq = new AssignOwnerRequest(
                    invId, invId,
                    body.get("actionId") != null ? body.get("actionId").toString() : null,
                    body.get("ownerId") != null ? body.get("ownerId").toString() : null,
                    body.get("owner") != null ? body.get("owner").toString() : null,
                    body.get("person") != null ? body.get("person").toString() : null,
                    td,
                    body.get("action") != null ? body.get("action").toString() : null,
                    body.get("recommendation") != null ? body.get("recommendation").toString() : null,
                    body.get("plan") != null ? body.get("plan").toString() : null,
                    body.get("actionType") != null ? body.get("actionType").toString() : null,
                    body.get("functionName") != null ? body.get("functionName").toString() : null,
                    body.get("remarks") != null ? body.get("remarks").toString() : null
            );
            return actions.assignOwner(assignReq);
        }

        // Standard ActionRequest
        Long invId = body.get("inventoryId") != null ? Long.valueOf(body.get("inventoryId").toString()) : null;
        LocalDate td = parseDate(body.get("targetDate"));
        ActionRequest r = new ActionRequest(
                invId,
                body.get("name") != null ? body.get("name").toString() : null,
                body.get("exception") != null ? body.get("exception").toString() : null,
                body.get("actionType") != null ? body.get("actionType").toString() : "Other approved corrective action",
                body.get("priority") != null ? body.get("priority").toString() : "P3",
                body.get("functionName") != null ? body.get("functionName").toString() : "Stores",
                body.get("person") != null ? body.get("person").toString() : (body.get("owner") != null ? body.get("owner").toString() : null),
                body.get("plan") != null ? body.get("plan").toString() : (body.get("action") != null ? body.get("action").toString() : ""),
                td,
                body.get("stage") != null ? body.get("stage").toString() : null,
                body.get("remarks") != null ? body.get("remarks").toString() : null
        );
        return actions.view(actions.create(r));
    }

    /** Update action (owner, target date, action plan, remarks). */
    @PutMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public Object update(@PathVariable String id, @RequestBody Map<String, Object> body) {
        LocalDate td = parseDate(body.get("targetDate"));
        ActionUpdateRequest req = new ActionUpdateRequest(
                body.get("owner") != null ? body.get("owner").toString() : null,
                body.get("person") != null ? body.get("person").toString() : null,
                body.get("ownerId") != null ? body.get("ownerId").toString() : null,
                td,
                body.get("action") != null ? body.get("action").toString() : null,
                body.get("plan") != null ? body.get("plan").toString() : null,
                body.get("actionType") != null ? body.get("actionType").toString() : null,
                body.get("functionName") != null ? body.get("functionName").toString() : null,
                body.get("remarks") != null ? body.get("remarks").toString() : null,
                body.get("priority") != null ? body.get("priority").toString() : null
        );
        return actions.updateAction(id, req);
    }

    @PostMapping("/{id}/update")
    @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public ResponseEntity<ActionDto> updatePost(@PathVariable String id, @RequestBody ActionUpdateRequest r) {
        return ResponseEntity.ok(actions.updateAction(id, r));
    }

    @PostMapping("/{id}/start")
    @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public Map<String, Object> start(@PathVariable String id) {
        return actions.view(actions.start(id));
    }

    /** Complete action (closure remarks, closed by, closed timestamp, status = CLOSED). */
    @PostMapping({"/{id}/complete", "/{id}/close"})
    @PreAuthorize("hasAnyAuthority('action.close','action.close.own')")
    public Object close(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body) {
        LocalDate cd = (body != null && body.get("closedDate") != null) ? parseDate(body.get("closedDate")) : LocalDate.now();
        String outcome = (body != null && body.get("outcome") != null) ? body.get("outcome").toString() : "Completed";
        String closure = (body != null && body.get("closure") != null) ? body.get("closure").toString()
                : (body != null && body.get("closureRemarks") != null) ? body.get("closureRemarks").toString() : "";
        String closedBy = (body != null && body.get("closedBy") != null) ? body.get("closedBy").toString() : null;

        ActionCompleteRequest completeReq = new ActionCompleteRequest(closure, closure, outcome, cd, closedBy);
        return actions.completeAction(id, completeReq);
    }

    /** Escalate action (escalation status, escalated by, escalated timestamp, remarks). */
    @PostMapping("/{id}/escalate")
    @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public ResponseEntity<ActionDto> escalate(@PathVariable String id, @RequestBody(required = false) ActionEscalateRequest r) {
        return ResponseEntity.ok(actions.escalateAction(id, r));
    }

    @PostMapping("/{id}/reopen")
    @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public Map<String, Object> reopen(@PathVariable String id) {
        return actions.view(actions.reopen(id));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('action.delete')")
    public void delete(@PathVariable String id) {
        actions.delete(id);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('view.actions')")
    public ResponseEntity<ActionDto> getOne(@PathVariable String id) {
        return ResponseEntity.ok(actions.toDto(actions.load(id)));
    }

    /** Export filtered closed actions to CSV with required 15 columns. */
    @GetMapping({"/closed/export/csv", "/register/export/csv"})
    @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportClosedCsv(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) String due,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(defaultValue = "closedDate") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDirection) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), null, stage,
                pick(function, fn), due, personId, null, null,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), 0, 100000, sortBy, sortDirection
        );
        List<com.unichem.inventory.domain.ActionItem> list = (stage != null && !stage.isBlank() && !"Closed".equalsIgnoreCase(stage))
                ? actions.findActionsForExport(req)
                : actions.findClosedActionsForExport(req);
        return InventoryController.csv(export.actionsClosedCsv(list), "Unichem_Closed_Actions_" + LocalDate.now() + ".csv");
    }

    /** Export filtered action register to CSV. */
    @GetMapping({"/export/csv", "/csv"})
    @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportCsv(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String actionStatus,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) String due,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String escalationStatus,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "targetDate") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDirection) {
        ActionFilterRequest req = new ActionFilterRequest(
                bu, plant, pick(dept, department), pick(cat, category), pick(status, stockStatus),
                pick(prio, priority), pick(owner, person), actionStatus, stage,
                pick(function, fn), due, personId, escalationStatus, overdue,
                pick(q, search), pick(materialCode, code), batch, pick(material, name), 0, 100000, sortBy, sortDirection
        );
        List<com.unichem.inventory.domain.ActionItem> list = actions.findActionsForExport(req);
        return InventoryController.csv(export.actionsCsv(list), "Unichem_Inventory_Actions_" + LocalDate.now() + ".csv");
    }

    /** Export action register (Excel by default, CSV if format=csv). */
    @GetMapping("/export")
    @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> export(
            @RequestParam(required = false) String format,
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant,
            @RequestParam(required = false) String cat,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String dept,
            @RequestParam(required = false) String department,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String stockStatus,
            @RequestParam(required = false) String prio,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) String owner,
            @RequestParam(required = false) String person,
            @RequestParam(required = false) String actionStatus,
            @RequestParam(required = false) String stage,
            @RequestParam(required = false) String function,
            @RequestParam(required = false) String fn,
            @RequestParam(required = false) String due,
            @RequestParam(required = false) Long personId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String materialCode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) String batch,
            @RequestParam(required = false) String material,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) String escalationStatus,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(defaultValue = "targetDate") String sortBy,
            @RequestParam(defaultValue = "asc") String sortDirection) {
        if ("csv".equalsIgnoreCase(format)) {
            return exportCsv(bu, plant, cat, category, dept, department, status, stockStatus, prio, priority,
                    owner, person, actionStatus, stage, function, fn, due, personId, q, search, materialCode, code, batch, material, name,
                    escalationStatus, overdue, sortBy, sortDirection);
        }
        return InventoryController.xlsx(export.actions(), "Unichem_Inventory_Actions_" + LocalDate.now() + ".xlsx");
    }
}
