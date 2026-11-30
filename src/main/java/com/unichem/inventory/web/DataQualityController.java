package com.unichem.inventory.web;

import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.ApprovalResultDto;
import com.unichem.inventory.dto.Dtos.ApproveExceptionsRequest;
import com.unichem.inventory.dto.Dtos.ApprovedLotDto;
import com.unichem.inventory.dto.Dtos.DataQualityRecordRequest;
import com.unichem.inventory.dto.Dtos.DataQualityResponseDto;
import com.unichem.inventory.dto.Dtos.DataQualitySummaryDto;
import com.unichem.inventory.dto.Dtos.DataSourceDto;
import com.unichem.inventory.dto.Dtos.ExceptionApprovalHistoryDto;
import com.unichem.inventory.dto.Dtos.ExceptionRecordDto;
import com.unichem.inventory.dto.Dtos.ExceptionSummaryDto;
import com.unichem.inventory.dto.Dtos.PagedResponse;
import com.unichem.inventory.dto.Dtos.RevokeLotRequest;
import com.unichem.inventory.dto.Dtos.RevokeResultDto;
import com.unichem.inventory.service.DataQualityService;
import com.unichem.inventory.service.InventoryService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Data Entry & Quality APIs used by the Angular screen. */
@RestController
@RequestMapping("/api/data-quality")
@RequiredArgsConstructor
public class DataQualityController {
    private final DataQualityService dataQuality;
    private final InventoryService inventory;

    @GetMapping("/summary")
    @PreAuthorize("hasAnyAuthority('data.edit','data.approve','view.inventory')")
    public DataQualitySummaryDto summary() { return dataQuality.summary(); }

    @GetMapping("/exception-summary")
    @PreAuthorize("hasAnyAuthority('data.edit','data.approve','view.inventory')")
    public List<ExceptionSummaryDto> exceptionSummary() { return dataQuality.exceptionSummary(); }

    @GetMapping("/data-source")
    @PreAuthorize("hasAnyAuthority('data.edit','data.approve','view.inventory')")
    public DataSourceDto dataSource() { return dataQuality.dataSource(); }

    /** Records to Fix — supports source, plant, resolved/unresolved, exception-type filters, paging and sorting. */
    @GetMapping({"/exceptions", "/records-to-fix"})
    @PreAuthorize("hasAnyAuthority('data.edit','data.approve','view.inventory')")
    public PagedResponse<ExceptionRecordDto> exceptions(
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String plant,
            @RequestParam(name = "showApproved", defaultValue = "false") boolean showApproved,
            @RequestParam(required = false) String status,
            @RequestParam(name = "exceptionType", required = false) String exceptionType,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @RequestParam(required = false) String sort) {
        return dataQuality.exceptions(source, plant, showApproved, status, exceptionType, page, size, sort);
    }

    /** Approves the selected exception rows (lots); aliases keep both UI contracts working. */
    @PostMapping({"/exceptions/approve", "/lots/approve"})
    @PreAuthorize("hasAuthority('data.approve')")
    public ApprovalResultDto approve(@Valid @RequestBody ApproveExceptionsRequest request) {
        return dataQuality.approve(request);
    }

    /** Reopens the exceptions cleared by one approval and returns the refreshed screen payload. */
    @PostMapping("/exception-approvals/{id}/revoke")
    @PreAuthorize("hasAuthority('data.approve')")
    public DataQualityResponseDto revoke(@PathVariable Long id) { return dataQuality.revoke(id); }

    /** Reopens every exception cleared for a lot. */
    @PostMapping("/lots/revoke")
    @PreAuthorize("hasAuthority('data.approve')")
    public RevokeResultDto revokeLot(@Valid @RequestBody RevokeLotRequest request) {
        return dataQuality.revokeLot(request);
    }

    @GetMapping("/exception-approvals")
    @PreAuthorize("hasAnyAuthority('data.approve','data.edit','audit.view')")
    public PagedResponse<ExceptionApprovalHistoryDto> approvals(
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return dataQuality.approvals(source, status, page, size);
    }

    /** Lot-level view of approvals: lot, source, exceptions, reason, requested and status. */
    @GetMapping({"/approved-lots", "/exception-approval-lots"})
    @PreAuthorize("hasAnyAuthority('data.approve','data.edit','audit.view')")
    public PagedResponse<ApprovedLotDto> approvedLots(
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return dataQuality.approvedLots(source, status, page, size);
    }

    /** Adds a Data Entry & Quality record using the existing validated inventory service. */
    @PostMapping("/records")
    @PreAuthorize("hasAuthority('data.edit')")
    public CalcItem createRecord(@Valid @RequestBody DataQualityRecordRequest request) {
        return inventory.create(request.toInventoryRequest());
    }

    /** Fix action: updates the underlying inventory record and refreshes its exceptions. */
    @PutMapping("/records/{id}")
    @PreAuthorize("hasAuthority('data.edit')")
    public CalcItem updateRecord(@PathVariable Long id, @Valid @RequestBody DataQualityRecordRequest request) {
        return inventory.update(id, request.toInventoryRequest());
    }
}
