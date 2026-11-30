package com.unichem.inventory.service;

import com.unichem.inventory.domain.AppUser;
import com.unichem.inventory.domain.DataQualityException;
import com.unichem.inventory.domain.ExceptionApproval;
import com.unichem.inventory.domain.ImportHistory;
import com.unichem.inventory.domain.ImportSource;
import com.unichem.inventory.domain.InventoryItem;
import com.unichem.inventory.domain.Plant;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.ApproveExceptionsRequest;
import com.unichem.inventory.dto.Dtos.DataQualitySummaryDto;
import com.unichem.inventory.dto.Dtos.PagedResponse;
import com.unichem.inventory.dto.Dtos.RevokeLotRequest;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.DataQualityExceptionRepository;
import com.unichem.inventory.repo.ExceptionApprovalRepository;
import com.unichem.inventory.repo.ImportHistoryRepository;
import com.unichem.inventory.repo.ImportSourceRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import com.unichem.inventory.repo.SyncLogRepository;
import com.unichem.inventory.web.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DataQualityServiceTest {
    @Mock private InventoryItemRepository inventoryRepo;
    @Mock private DataQualityExceptionRepository exceptionRepo;
    @Mock private ExceptionApprovalRepository approvalRepo;
    @Mock private ImportSourceRepository importRepo;
    @Mock private ImportHistoryRepository importHistoryRepo;
    @Mock private SyncLogRepository syncLogRepo;
    @Mock private CalcService calc;
    @Mock private SettingsService settings;
    @Mock private CurrentUserService current;
    @Mock private MasterLookup lookup;
    @Mock private AuditService audit;

    @InjectMocks private DataQualityService service;

    private static final String PLANT = "PLANT-A";

    @BeforeEach
    void setUp() {
        Plant plant = new Plant();
        plant.setName(PLANT);
        plant.setSapCode("1000");
        when(lookup.ctx()).thenReturn(new MasterLookup.Ctx(
                List.of(plant), List.of(), List.of(), List.of(), List.of(), List.of()));
        when(settings.thresholds()).thenReturn(new Thresholds(30, 60, 90, 180, 120, 90, 30, 100000, 4));
        when(current.visiblePlants()).thenReturn(Set.of(PLANT));
    }

    @Test
    void summaryIsDerivedFromPersistedExceptionsAndImportMetadata() {
        InventoryItem bad = item(1L, "RM-101", "B001");
        InventoryItem good = item(2L, "RM-102", "B002");
        when(inventoryRepo.findAll()).thenReturn(List.of(bad, good));
        when(calc.calc(any(InventoryItem.class), any(Thresholds.class), any(MasterLookup.Ctx.class)))
                .thenAnswer(inv -> {
                    InventoryItem i = inv.getArgument(0);
                    return calcItem(i, i.getId() == 1L ? 0 : 120);
                });

        DataQualityException open = exception(10L, 1L, "IMPORT-7|1|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN);
        DataQualityException approved = exception(11L, 2L, "IMPORT-7|2|ZERO_STOCK_QUANTITY", DataQualityService.STATUS_APPROVED);
        when(exceptionRepo.findAll()).thenReturn(List.of(open, approved));

        ImportSource source = new ImportSource();
        source.setId(7L);
        source.setSource("File import");
        source.setImportType("SAPSTOCK");
        source.setFileName("SAP_Inventory_2026.xlsx");
        source.setImportedAt(OffsetDateTime.parse("2026-11-30T09:15:00+05:30"));
        source.setRecordsImported(250);
        source.setExceptionsGenerated(2);
        when(importRepo.findTopByOrderByImportedAtDescIdDesc()).thenReturn(Optional.of(source));

        DataQualitySummaryDto summary = service.summary();

        assertThat(summary.records()).isEqualTo(2);
        assertThat(summary.batches()).isEqualTo(2);
        assertThat(summary.exceptions()).isEqualTo(1);
        assertThat(summary.exceptionTypes()).isEqualTo(1);
        assertThat(summary.cleared()).isEqualTo(1);
        assertThat(summary.dataSource()).isEqualTo("File import (SAP_Inventory_2026.xlsx)");
        assertThat(summary.sourceFileName()).isEqualTo("SAP_Inventory_2026.xlsx");
        assertThat(summary.importType()).isEqualTo("SAPSTOCK");
        assertThat(summary.importedAt()).contains("2026-11-30T09:15");
        assertThat(summary.recordsImported()).isEqualTo(250);
        assertThat(summary.exceptionsGenerated()).isEqualTo(2);
        assertThat(summary.totalRecords()).isEqualTo(2);
        assertThat(summary.totalMaterials()).isEqualTo(2);
        assertThat(summary.totalExceptions()).isEqualTo(1);
        assertThat(summary.clearedByLotApproval()).isEqualTo(1);
        assertThat(summary.approvedLots()).isEqualTo(1);
        assertThat(summary.dataSourceFileName()).isEqualTo("SAP_Inventory_2026.xlsx");
        assertThat(summary.dataSourceStatus()).isEqualTo("OK");
        assertThat(summary.lastSyncDateTime()).contains("2026-11-30T09:15");
    }

    @Test
    void approveStoresStatusApproverReasonAndAuditTrail() {
        DataQualityException first = exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN);
        DataQualityException second = exception(12L, 2L, "MANUAL|2|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN);
        when(exceptionRepo.findAllById(Set.of(10L, 12L))).thenReturn(List.of(first, second));
        AppUser user = new AppUser();
        user.setUsername("reviewer");
        user.setName("QA Reviewer");
        when(current.require()).thenReturn(user);

        var result = service.approve(new ApproveExceptionsRequest(List.of(10L, 12L), "Reviewed and approved"));

        assertThat(result.approvedCount()).isEqualTo(2);
        assertThat(result.approvedIds()).containsExactly(10L, 12L);
        assertThat(first.getStatus()).isEqualTo(DataQualityService.STATUS_APPROVED);
        assertThat(first.getPreviousStatus()).isEqualTo(DataQualityService.STATUS_OPEN);
        assertThat(first.getApprovedBy()).isEqualTo("QA Reviewer");
        assertThat(first.getApprovalReason()).isEqualTo("Reviewed and approved");
        assertThat(first.getApprovedAt()).isNotNull();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ExceptionApproval>> history = ArgumentCaptor.forClass(List.class);
        verify(approvalRepo).saveAll(history.capture());
        assertThat(history.getValue()).hasSize(2);
        ExceptionApproval row = history.getValue().get(0);
        assertThat(row.getExceptionId()).isEqualTo(10L);
        assertThat(row.getApprover()).isEqualTo("QA Reviewer");
        assertThat(row.getPreviousStatus()).isEqualTo("OPEN");
        assertThat(row.getNewStatus()).isEqualTo("Approved");
        assertThat(row.getReason()).isEqualTo("Reviewed and approved");

        verify(audit).log(eq("Data exception approved"),
                argThat(detail -> detail.contains("Exception 10") && detail.contains("OPEN->APPROVED")
                        && detail.contains("QA Reviewer") && detail.contains("Reviewed and approved")),
                eq("data_quality_exception"), eq("10"), eq("reviewer"));
    }

    @Test
    void approveRejectsMissingAndAlreadyHandledExceptions() {
        when(exceptionRepo.findAllById(Set.of(99L))).thenReturn(List.of());
        assertThatThrownBy(() -> service.approve(List.of(99L), "ok"))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("99");

        DataQualityException approved = exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_APPROVED);
        when(exceptionRepo.findAllById(Set.of(10L))).thenReturn(List.of(approved));
        assertThatThrownBy(() -> service.approve(List.of(10L), "ok"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not open");
    }

    @Test
    void approveRejectsExceptionsOutsideUserScope() {
        DataQualityException outside = exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN);
        outside.setPlant("OTHER-PLANT");
        when(exceptionRepo.findAllById(Set.of(10L))).thenReturn(List.of(outside));
        AppUser user = new AppUser();
        user.setUsername("reviewer");
        when(current.require()).thenReturn(user);

        assertThatThrownBy(() -> service.approve(List.of(10L), "ok"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("outside your data access");
        verify(exceptionRepo, never()).saveAll(anyList());
    }

    @Test
    void recordsToFixFiltersAndPaginates() {
        when(inventoryRepo.findAll()).thenReturn(List.of());
        when(exceptionRepo.findAll()).thenReturn(List.of());
        DataQualityException row = exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN);
        when(exceptionRepo.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 2), 5));

        PagedResponse<?> page = service.exceptions("File import", PLANT, false, null, "UNIT_COST_MISSING", 0, 2, "code,asc");

        assertThat(page.records()).hasSize(1);
        assertThat(page.totalElements()).isEqualTo(5);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.totalPages()).isEqualTo(3);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(exceptionRepo).findAll(any(Specification.class), pageable.capture());
        assertThat(pageable.getValue().getSort().getOrderFor("code").getDirection())
                .isEqualTo(org.springframework.data.domain.Sort.Direction.ASC);
    }

    @Test
    void approvalHistoryExposesApproverAndBothDates() {
        ExceptionApproval row = new ExceptionApproval();
        row.setId(31L);
        row.setExceptionId(10L);
        row.setIssueId(10L);
        row.setSource("File import");
        row.setException("Unit cost missing / zero");
        row.setReason("Reviewed");
        row.setRequester("QA Reviewer");
        row.setApprover("QA Reviewer");
        row.setStatus("Approved");
        row.setCreatedAt(OffsetDateTime.parse("2026-11-30T09:15:00+05:30"));
        row.setApprovedAt(OffsetDateTime.parse("2026-11-30T09:20:00+05:30"));
        when(approvalRepo.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(row), PageRequest.of(0, 25), 1));

        var page = service.approvals("File import", "Approved", 0, 25);

        assertThat(page.totalElements()).isEqualTo(1);
        assertThat(page.records().get(0).exceptionId()).isEqualTo(10L);
        assertThat(page.records().get(0).approver()).isEqualTo("QA Reviewer");
        assertThat(page.records().get(0).createdDate()).contains("2026-11-30T09:15");
        assertThat(page.records().get(0).approvedDate()).contains("2026-11-30T09:20");
    }

    @Test
    void recordImportPersistsOriginalFilenameCountsAndDynamicSource() {
        when(inventoryRepo.findAll()).thenReturn(List.of());
        when(exceptionRepo.findAll()).thenReturn(List.of());
        when(importRepo.save(any(ImportSource.class))).thenAnswer(inv -> {
            ImportSource row = inv.getArgument(0);
            if (row.getId() == null) row.setId(7L);
            return row;
        });

        service.recordImport("File import", "SAPSTOCK", "SAP_Inventory_2026.xlsx", 250, "importer");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ImportSource> rows = ArgumentCaptor.forClass(ImportSource.class);
        verify(importRepo, times(2)).save(rows.capture());
        ImportSource saved = rows.getValue();
        assertThat(saved.getSource()).isEqualTo("File import");
        assertThat(saved.getImportType()).isEqualTo("SAPSTOCK");
        assertThat(saved.getFileName()).isEqualTo("SAP_Inventory_2026.xlsx");
        assertThat(saved.getRecordsImported()).isEqualTo(250);
        assertThat(saved.getImportedBy()).isEqualTo("importer");
        assertThat(saved.getImportedAt()).isNotNull();
    }

    @Test
    void exceptionSummaryGroupsOpenExceptionsByType() {
        InventoryItem bad = item(1L, "RM-101", "B001");
        when(inventoryRepo.findAll()).thenReturn(List.of(bad));
        when(calc.calc(any(InventoryItem.class), any(Thresholds.class), any(MasterLookup.Ctx.class)))
                .thenAnswer(inv -> calcItem(inv.getArgument(0), 0));
        DataQualityException open = exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN);
        DataQualityException cleared = exception(11L, 2L, "MANUAL|2|ZERO_STOCK_QUANTITY", DataQualityService.STATUS_APPROVED);
        when(exceptionRepo.findAll()).thenReturn(List.of(open, cleared));

        var rows = service.exceptionSummary();

        assertThat(rows).filteredOn(r -> "UNIT_COST_MISSING".equals(r.exceptionType()))
                .singleElement().extracting("count").isEqualTo(1L);
        assertThat(rows).filteredOn(r -> "ZERO_STOCK_QUANTITY".equals(r.exceptionType()))
                .singleElement().extracting("count").isEqualTo(0L);
        assertThat(rows).filteredOn(r -> "UNIT_COST_MISSING".equals(r.exceptionType()))
                .singleElement().extracting("description")
                .isEqualTo("Unit cost missing / zero — value cannot be computed");
    }

    @Test
    void dataSourceComesFromExistingImportHistory() {
        ImportHistory history = new ImportHistory();
        history.setFileName("SAP_Latest.xlsx");
        history.setImportType("AUTOMATIC");
        history.setStatus("SUCCESS");
        history.setFailedRecords(3);
        history.setImportStartedAt(OffsetDateTime.parse("2026-11-30T09:10:00+05:30"));
        history.setImportCompletedAt(OffsetDateTime.parse("2026-11-30T09:15:00+05:30"));
        when(importHistoryRepo.findTopByOrderByImportStartedAtDesc()).thenReturn(Optional.of(history));

        var source = service.dataSource();

        assertThat(source.fileName()).isEqualTo("SAP_Latest.xlsx");
        assertThat(source.source()).isEqualTo("AUTOMATIC");
        assertThat(source.importStatus()).isEqualTo("SUCCESS");
        assertThat(source.warningCount()).isEqualTo(3);
        assertThat(source.importDate()).contains("2026-11-30T09:15");
    }

    @Test
    void approvedLotsGroupExceptionsAndRevokeLotReopensThem() {
        ExceptionApproval approval = new ExceptionApproval();
        approval.setId(31L);
        approval.setExceptionId(10L);
        approval.setIssueId(10L);
        approval.setCode("RM-101");
        approval.setBatch("B001");
        approval.setPlant(PLANT);
        approval.setSource("File import");
        approval.setExceptionType("UNIT_COST_MISSING");
        approval.setException("Unit cost missing / zero");
        approval.setReason("Reviewed");
        approval.setRequester("QA Reviewer");
        approval.setStatus("Approved");
        approval.setCreatedAt(OffsetDateTime.parse("2026-11-30T09:15:00+05:30"));
        approval.setApprovedAt(OffsetDateTime.parse("2026-11-30T09:20:00+05:30"));
        when(approvalRepo.findAll(any(Specification.class), any(Sort.class))).thenReturn(List.of(approval));

        var page = service.approvedLots(null, null, 0, 25);

        assertThat(page.records()).hasSize(1);
        assertThat(page.records().get(0).lot()).isEqualTo("B001");
        assertThat(page.records().get(0).exceptions()).containsExactly("UNIT_COST_MISSING");
        assertThat(page.records().get(0).reason()).isEqualTo("Reviewed");
        assertThat(page.records().get(0).requester()).isEqualTo("QA Reviewer");
        assertThat(page.records().get(0).status()).isEqualTo("Approved");

        DataQualityException reopened = exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_APPROVED);
        when(approvalRepo.findAll(any(Specification.class))).thenReturn(List.of(approval));
        when(exceptionRepo.findById(10L)).thenReturn(Optional.of(reopened));
        AppUser user = new AppUser();
        user.setUsername("reviewer");
        user.setName("QA Reviewer");
        when(current.require()).thenReturn(user);

        var result = service.revokeLot(new RevokeLotRequest("B001", null, null, null));

        assertThat(result.revokedCount()).isEqualTo(1);
        assertThat(approval.getStatus()).isEqualTo("Revoked");
        assertThat(approval.getUpdatedAt()).isNotNull();
        assertThat(reopened.getStatus()).isEqualTo(DataQualityService.STATUS_OPEN);
        verify(audit).log(eq("Data exception approval revoked"), anyString(),
                eq("data_quality_exception"), eq("10"), eq("reviewer"));
    }

    @Test
    void legacyIssuesBackfillsExceptionsFromExistingInventory() {
        InventoryItem bad = item(1L, "RM-101", "B001");
        when(inventoryRepo.findAll()).thenReturn(List.of(bad));
        when(calc.calc(any(InventoryItem.class), any(Thresholds.class), any(MasterLookup.Ctx.class)))
                .thenAnswer(inv -> calcItem(inv.getArgument(0), 0));
        when(exceptionRepo.count()).thenReturn(0L);
        List<DataQualityException> stored = new ArrayList<>();
        when(exceptionRepo.findAll()).thenAnswer(inv -> stored);
        when(exceptionRepo.saveAll(anyList())).thenAnswer(inv -> {
            stored.addAll(inv.getArgument(0));
            return stored;
        });

        var rows = service.legacyIssues();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("exceptionType", "UNIT_COST_MISSING");
        verify(exceptionRepo).saveAll(anyList());
    }

    @Test
    void legacyIssuesDoesNotRecalculateAlreadyPersistedExceptions() {
        when(exceptionRepo.count()).thenReturn(1L);
        when(exceptionRepo.findAll()).thenReturn(List.of(
                exception(10L, 1L, "MANUAL|1|UNIT_COST_MISSING", DataQualityService.STATUS_OPEN)));

        var rows = service.legacyIssues();

        assertThat(rows).hasSize(1);
        verify(exceptionRepo, never()).saveAll(anyList());
    }

    @Test
    void syncInventoryItemRecalculatesOnlyThatRecord() {
        InventoryItem item = item(1L, "RM-101", "B001");
        when(inventoryRepo.findById(1L)).thenReturn(Optional.of(item));
        when(calc.calc(any(InventoryItem.class), any(Thresholds.class), any(MasterLookup.Ctx.class)))
                .thenAnswer(inv -> calcItem(inv.getArgument(0), 0));
        DataQualityException stale = exception(10L, 1L, "MANUAL|1|ZERO_STOCK_QUANTITY", DataQualityService.STATUS_OPEN);
        stale.setExceptionType("ZERO_STOCK_QUANTITY");
        DataQualityException other = exception(11L, 2L, "MANUAL|2|ZERO_STOCK_QUANTITY", DataQualityService.STATUS_OPEN);
        other.setExceptionType("ZERO_STOCK_QUANTITY");
        when(exceptionRepo.findAll()).thenReturn(List.of(stale, other));

        service.syncInventoryItem(1L);

        assertThat(stale.getStatus()).isEqualTo(DataQualityService.STATUS_RESOLVED);
        assertThat(other.getStatus()).isEqualTo(DataQualityService.STATUS_OPEN);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DataQualityException>> saved = ArgumentCaptor.forClass(List.class);
        verify(exceptionRepo).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(DataQualityException::getInventoryId)
                .contains(1L).doesNotContain(2L);
    }

    private static InventoryItem item(Long id, String code, String batch) {
        InventoryItem i = new InventoryItem();
        i.setId(id);
        i.setBuCode("API");
        i.setPlant(PLANT);
        i.setMatType("Consumable");
        i.setCode(code);
        i.setName("Test Material");
        i.setBatch(batch);
        return i;
    }

    private static CalcItem calcItem(InventoryItem i, double unitCost) {
        double qty = 10;
        LocalDate receipt = LocalDate.now().minusDays(5);
        return new CalcItem(i.getId(), i.getBuCode(), i.getPlant(), i.getMatType(), "Production", null,
                i.getCode(), i.getName(), i.getBatch(), "KG", "SL1",
                10, 0, 0, unitCost, receipt, null, null, null, "Expiry", null, null, null,
                qty, qty * unitCost, qty * unitCost, 0, 0,
                receipt, 5, 30, 0, 0, 30, 0,
                "Stable", "0-30", "≤30", List.of(), false, "Active",
                List.of(), 0, "P3", i.itemKey());
    }

    private static DataQualityException exception(Long id, Long inventoryId, String key, String status) {
        DataQualityException e = new DataQualityException();
        e.setId(id);
        e.setInventoryId(inventoryId);
        e.setDedupeKey(key);
        e.setBuCode("API");
        e.setPlant(PLANT);
        e.setCode("RM-101");
        e.setBatch("B001");
        e.setSource("File import");
        e.setSourceFile("SAP_Inventory_2026.xlsx");
        e.setImportId(7L);
        e.setExceptionType("UNIT_COST_MISSING");
        e.setExceptionMessage("Unit cost missing / zero — value cannot be computed");
        e.setStatus(status);
        e.setCreatedAt(OffsetDateTime.now());
        e.setUpdatedAt(OffsetDateTime.now());
        return e;
    }
}
