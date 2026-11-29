package com.unichem.inventory.web;

import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.service.AnalyticsService;
import com.unichem.inventory.service.MasterService;
import com.unichem.inventory.service.SettingsService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * REST APIs for Business Units and Organization Sidebar Hierarchy.
 * Synchronizes Configuration -> Masters -> Business Units and Organization -> Business Units -> Plants.
 */
@RestController
@RequestMapping("/api")
public class BusinessUnitController {
    private final MasterService masters;
    private final SettingsService settings;
    private final AnalyticsService analytics;

    @Autowired
    public BusinessUnitController(
            MasterService masters,
            SettingsService settings,
            @Autowired(required = false) AnalyticsService analytics) {
        this.masters = masters;
        this.settings = settings;
        this.analytics = analytics;
    }

    public BusinessUnitController(MasterService masters, SettingsService settings) {
        this(masters, settings, null);
    }

    /**
     * Dynamic Business Unit-wise Comparison dashboard endpoint.
     * GET /api/dashboard/business-unit-comparison
     */
    @GetMapping("/dashboard/business-unit-comparison")
    @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<BusinessUnitComparisonResponseDto> getBusinessUnitComparison(
            @RequestParam(required = false) String bu,
            @RequestParam(required = false) Long businessUnitId,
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
        String effectiveCat = (cat != null && !cat.isBlank()) ? cat : category;
        String effectiveStatus = (status != null && !status.isBlank()) ? status : stockStatus;
        String effectiveDept = (dept != null && !dept.isBlank()) ? dept : department;
        String effectiveQ = (q != null && !q.isBlank()) ? q : search;
        return ResponseEntity.ok(analytics.businessUnitComparison(
                InventoryController.filter(
                        bu,
                        plant,
                        effectiveCat,
                        effectiveStatus,
                        effectiveDept,
                        loc,
                        effectiveQ,
                        minValue,
                        from,
                        to
                ),
                businessUnitId
        ));
    }

    /**
     * A. Get all Business Units
     * GET /api/business-units
     */
    @GetMapping("/business-units")
    public ApiResponse<List<BusinessUnitDto>> getAllBusinessUnits(
            @RequestParam(required = false) Long organizationId,
            @RequestParam(defaultValue = "false") boolean includeInactive) {
        return ApiResponse.ok(masters.getAllBusinessUnits(organizationId, includeInactive));
    }

    /**
     * B. Get Business Unit by ID
     * GET /api/business-units/{id}
     */
    @GetMapping("/business-units/{id}")
    public ResponseEntity<BusinessUnitDto> getBusinessUnitById(@PathVariable String id) {
        BusinessUnitDto dto = isNumeric(id)
                ? masters.getBusinessUnitById(Long.parseLong(id.trim()))
                : masters.getBusinessUnitByIdentifier(id);
        return ResponseEntity.ok(dto);
    }

    /**
     * C. Create Business Unit
     * POST /api/business-units
     */
    @PostMapping("/business-units")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<BusinessUnitDto> createBusinessUnit(@Valid @RequestBody BusinessUnitRequest request) {
        BusinessUnitDto created = masters.createBusinessUnit(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * D. Update Business Unit
     * PUT /api/business-units/{id}
     */
    @PutMapping("/business-units/{id}")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<BusinessUnitDto> updateBusinessUnit(
            @PathVariable String id,
            @Valid @RequestBody BusinessUnitRequest request) {
        BusinessUnitDto updated = isNumeric(id)
                ? masters.updateBusinessUnit(Long.parseLong(id.trim()), request)
                : masters.updateBusinessUnitByIdentifier(id, request);
        return ResponseEntity.ok(updated);
    }

    /**
     * E. Delete Business Unit
     * DELETE /api/business-units/{id}
     */
    @DeleteMapping("/business-units/{id}")
    @PreAuthorize("hasAuthority('masters.edit')")
    public ResponseEntity<Map<String, Object>> deleteBusinessUnit(@PathVariable String id) {
        if (isNumeric(id)) {
            masters.deleteBusinessUnit(Long.parseLong(id.trim()));
        } else {
            masters.deleteBusinessUnitByIdentifier(id);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("message", "Business Unit deleted successfully");
        return ResponseEntity.ok(body);
    }

    /**
     * F. Get Plants by Business Unit
     * GET /api/business-units/{id}/plants
     */
    @GetMapping("/business-units/{id}/plants")
    public ResponseEntity<List<PlantDto>> getPlantsByBusinessUnit(@PathVariable String id) {
        List<PlantDto> plants = isNumeric(id)
                ? masters.getPlantsByBusinessUnit(Long.parseLong(id.trim()))
                : masters.getPlantsByBusinessUnitIdentifier(id);
        return ResponseEntity.ok(plants);
    }

    /**
     * G. Get Organization Sidebar Hierarchy
     * GET /api/organizations/{organizationId}/hierarchy
     */
    @GetMapping("/organizations/{organizationId}/hierarchy")
    public ResponseEntity<OrganizationHierarchyDto> getOrganizationHierarchy(@PathVariable Long organizationId) {
        String companyShort = settings != null ? settings.get("companyShort", "Unichem") : "Unichem";
        return ResponseEntity.ok(masters.getOrganizationHierarchy(organizationId, companyShort));
    }

    /**
     * H. Get Responsible Functions (clean string names by default, or full objects when format=full)
     * GET /api/functions
     */
    @GetMapping("/functions")
    public ResponseEntity<List<?>> getFunctions(
            @RequestParam(defaultValue = "true") boolean activeOnly,
            @RequestParam(defaultValue = "names") String format) {
        if ("objects".equalsIgnoreCase(format) || "full".equalsIgnoreCase(format) || "entities".equalsIgnoreCase(format)) {
            return ResponseEntity.ok(masters.getAllFunctions(activeOnly));
        }
        return ResponseEntity.ok(masters.getFunctionNames(activeOnly));
    }

    /**
     * I. Get Action Types (clean string names by default, or full objects when format=full)
     * GET /api/action-types
     */
    @GetMapping("/action-types")
    public ResponseEntity<List<?>> getActionTypes(
            @RequestParam(defaultValue = "true") boolean activeOnly,
            @RequestParam(defaultValue = "names") String format) {
        if ("objects".equalsIgnoreCase(format) || "full".equalsIgnoreCase(format) || "entities".equalsIgnoreCase(format)) {
            return ResponseEntity.ok(masters.getAllActionTypes(activeOnly));
        }
        return ResponseEntity.ok(masters.getActionTypeNames(activeOnly));
    }

    private static boolean isNumeric(String s) {
        if (s == null || s.isBlank()) return false;
        String t = s.trim();
        for (int i = 0; i < t.length(); i++) {
            if (!Character.isDigit(t.charAt(i))) return false;
        }
        return true;
    }
}
