package com.unichem.inventory.web;

import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.service.AutomaticImportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST Controller for Automatic Daily SAP Inventory Import configuration, execution, status, and history.
 */
@RestController
@RequestMapping({"/api/automatic-import", "/api/import/automatic", "/api/sap-import"})
@RequiredArgsConstructor
public class AutomaticImportController {
    private final AutomaticImportService automaticImportService;

    /**
     * Get configuration
     * GET /api/automatic-import/config
     */
    @GetMapping("/config")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit','import.data')")
    public ResponseEntity<AutomaticImportConfigDto> getConfig(
            @RequestParam(required = false) Long organizationId) {
        return ResponseEntity.ok(automaticImportService.getConfig(organizationId));
    }

    /**
     * Save configuration
     * PUT /api/automatic-import/config
     */
    @PutMapping("/config")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<AutomaticImportConfigDto> saveConfig(
            @Valid @RequestBody AutomaticImportConfigRequest request) {
        return ResponseEntity.ok(automaticImportService.saveConfig(request));
    }

    /**
     * Enable automation
     * POST /api/automatic-import/enable
     */
    @PostMapping("/enable")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<AutomaticImportStatusDto> enable(
            @RequestParam(required = false) Long organizationId) {
        return ResponseEntity.ok(automaticImportService.enable(organizationId));
    }

    /**
     * Disable automation
     * POST /api/automatic-import/disable
     */
    @PostMapping("/disable")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<AutomaticImportStatusDto> disable(
            @RequestParam(required = false) Long organizationId) {
        return ResponseEntity.ok(automaticImportService.disable(organizationId));
    }

    /**
     * Run import immediately. Both /run and /run-now call the same service as the scheduler.
     * POST /api/import/automatic/run
     * POST /api/automatic-import/run-now
     */
    @PostMapping({"/run", "/run-now"})
    @PreAuthorize("hasAnyAuthority('import.data','sap.config','masters.edit')")
    public ResponseEntity<ImportHistoryDto> runNow(
            @RequestParam(required = false) Long organizationId,
            @RequestParam(defaultValue = "false") boolean force,
            @RequestBody(required = false) AutomaticImportConfigRequest request) {
        Long effectiveOrgId = organizationId != null ? organizationId : (request != null ? request.organizationId() : null);
        return ResponseEntity.ok(automaticImportService.runNow(effectiveOrgId, force));
    }

    /** GET /api/automatic-import/scheduler — flexible daily schedule list. */
    @GetMapping("/scheduler")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit','import.data','view.inventory')")
    public ResponseEntity<SapImportSchedulerDto> getScheduler(
            @RequestParam(required = false) Long organizationId) {
        return ResponseEntity.ok(automaticImportService.getScheduler(organizationId));
    }

    /** PUT /api/automatic-import/scheduler — replace the full daily schedule list. */
    @PutMapping("/scheduler")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<SapImportSchedulerDto> saveScheduler(
            @RequestParam(required = false) Long organizationId,
            @RequestBody SapImportSchedulerSaveRequest request) {
        SapImportSchedulerSaveRequest body = request == null
                ? new SapImportSchedulerSaveRequest(null, List.of()) : request;
        return ResponseEntity.ok(automaticImportService.saveScheduler(
                organizationId, body.enabled(), body.importDirectory(), body.timezone(), body.schedules()));
    }

    /** POST /api/automatic-import/scheduler/schedules */
    @PostMapping("/scheduler/schedules")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<SapImportSchedulerDto> addSchedule(
            @RequestParam(required = false) Long organizationId,
            @RequestBody SapImportScheduleRequest request) {
        return ResponseEntity.ok(automaticImportService.addSchedule(organizationId, request));
    }

    /** PUT /api/automatic-import/scheduler/schedules/{id} */
    @PutMapping("/scheduler/schedules/{id}")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<SapImportSchedulerDto> updateSchedule(
            @RequestParam(required = false) Long organizationId,
            @PathVariable Long id,
            @RequestBody SapImportScheduleRequest request) {
        return ResponseEntity.ok(automaticImportService.updateSchedule(organizationId, id, request));
    }

    /** DELETE /api/automatic-import/scheduler/schedules/{id} */
    @DeleteMapping("/scheduler/schedules/{id}")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit')")
    public ResponseEntity<SapImportSchedulerDto> deleteSchedule(
            @RequestParam(required = false) Long organizationId,
            @PathVariable Long id) {
        return ResponseEntity.ok(automaticImportService.deleteSchedule(organizationId, id));
    }

    /**
     * Get automation status
     * GET /api/automatic-import/status
     */
    @GetMapping("/status")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit','import.data','view.inventory')")
    public ResponseEntity<AutomaticImportStatusDto> getStatus(
            @RequestParam(required = false) Long organizationId) {
        return ResponseEntity.ok(automaticImportService.getStatus(organizationId));
    }

    /**
     * Get import history as the array the existing Data Entry & Quality and Import screens consume.
     * Pagination parameters remain accepted for compatibility; the newest 200 rows are returned.
     * GET /api/automatic-import/history
     */
    @GetMapping("/history")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit','import.data','audit.view')")
    public ResponseEntity<List<ImportHistoryDto>> getHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "200") int size) {
        return ResponseEntity.ok(automaticImportService.getHistory(page, size).getContent());
    }

    /**
     * Get import history details by ID
     * GET /api/automatic-import/history/{id}
     */
    @GetMapping("/history/{id}")
    @PreAuthorize("hasAnyAuthority('sap.config','masters.edit','import.data','audit.view')")
    public ResponseEntity<ImportHistoryDto> getHistoryById(@PathVariable Long id) {
        return ResponseEntity.ok(automaticImportService.getHistoryById(id));
    }
}
