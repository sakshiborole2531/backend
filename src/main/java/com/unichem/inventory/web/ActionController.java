package com.unichem.inventory.web;

import com.unichem.inventory.dto.Dtos.ActionRequest;
import com.unichem.inventory.dto.Dtos.CloseRequest;
import com.unichem.inventory.dto.Dtos.OwnershipActionClosureDashboardDto;
import com.unichem.inventory.dto.Dtos.OwnershipByFunctionDto;
import com.unichem.inventory.dto.Dtos.UpcomingActionDto;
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

    @GetMapping @PreAuthorize("hasAuthority('view.actions')")
    public List<Map<String, Object>> list() { return actions.visible().stream().map(actions::view).toList(); }

    @GetMapping("/queue") @PreAuthorize("hasAuthority('view.actions')")
    public List<Map<String, Object>> queue(@RequestParam(defaultValue = "All") String prio) { return actions.queue(prio); }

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

    @GetMapping({"/ownership-by-function", "/by-function"})
    @PreAuthorize("hasAnyAuthority('view.actions','view.inventory')")
    public ResponseEntity<List<OwnershipByFunctionDto>> ownershipByFunction(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) String plant) {
        return ResponseEntity.ok(analytics.ownershipActionClosureDashboard(
                InventoryController.filter(bu, plant, null, null, null, null, null, null, null, null),
                null
        ).ownershipByFunction());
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

    @PostMapping @PreAuthorize("hasAuthority('action.create')")
    public Map<String, Object> create(@Valid @RequestBody ActionRequest r) { return actions.view(actions.create(r)); }

    @PutMapping("/{id}") @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public Map<String, Object> update(@PathVariable String id, @Valid @RequestBody ActionRequest r) { return actions.view(actions.update(id, r)); }

    @PostMapping("/{id}/start") @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public Map<String, Object> start(@PathVariable String id) { return actions.view(actions.start(id)); }

    @PostMapping("/{id}/close") @PreAuthorize("hasAnyAuthority('action.close','action.close.own')")
    public Map<String, Object> close(@PathVariable String id, @Valid @RequestBody CloseRequest r) { return actions.view(actions.close(id, r)); }

    @PostMapping("/{id}/reopen") @PreAuthorize("hasAnyAuthority('action.update','action.update.own')")
    public Map<String, Object> reopen(@PathVariable String id) { return actions.view(actions.reopen(id)); }

    @DeleteMapping("/{id}") @PreAuthorize("hasAuthority('action.delete')")
    public void delete(@PathVariable String id) { actions.delete(id); }

    @GetMapping("/export") @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> export() { return InventoryController.xlsx(export.actions(), "Unichem_Inventory_Actions_" + LocalDate.now() + ".xlsx"); }
}
