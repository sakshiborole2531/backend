package com.unichem.inventory.dto;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Request / response payloads. */
public final class Dtos {
    private Dtos() {}

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {}
    public record SetupRequest(@NotBlank String name, @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{3,}") String username,
                               @Email String email, String designation, @NotBlank String password) {}
    public record ChangePasswordRequest(String currentPassword, @NotBlank String newPassword) {}
    public record TokenResponse(String token, MeResponse user) {}
    public record MeResponse(Long id, String username, String name, String email, String phone, String empId,
                             String designation, String department, String location, String functionName,
                             String role, String roleLabel, boolean scopeAll, Set<String> scopeBus, Set<String> scopeUnits,
                             Set<String> permissions, List<String> allowedBusinessUnits, boolean mustChange, String theme,
                             String lastLogin, String validUntil) {}
    public record UserPermissionsResponse(Set<String> actions, List<String> businessUnits, List<String> plants, boolean scopeAll) {}
    public record ProfileUpdate(@NotBlank String name, @Email String email, String phone, String empId, String designation,
                                String department, String location, String theme) {}

    public record InventoryRequest(
            @NotBlank String plant, @NotBlank String matType, String dept, String subCat,
            @NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String name, @Size(max = 40) String batch,
            String uom, String storageLoc,
            @PositiveOrZero BigDecimal unrestrictedQty, @PositiveOrZero BigDecimal qualityQty, @PositiveOrZero BigDecimal blockedQty,
            @NotNull @PositiveOrZero BigDecimal unitCost,
            LocalDate receiptDate, LocalDate lyingSince, LocalDate mfgDate, LocalDate expiryDate, String dateType,
            LocalDate lastIssueDate, String blockReason, String remarks) {}

    public record ActionRequest(Long inventoryId, String name, String exception, @NotBlank String actionType,
                                @Pattern(regexp = "P[123]") String priority, @NotBlank String functionName, String person,
                                @NotBlank @Size(max = 1000) String plan, LocalDate targetDate, String stage, String remarks) {}
    public record CloseRequest(@NotNull LocalDate closedDate, @NotBlank String outcome, @NotBlank String closure) {}

    public record ImportRow(int row, String status, Map<String, Object> record, List<String> errors, List<String> warnings) {}
    public record ImportResult(String file, String format, String mode, int rowsRead, int ready, int warnings, int skipped,
                               int added, int updated, double value, List<String> missingColumns, List<ImportRow> rows, boolean committed) {}

    public record UserRequest(@NotBlank String name, @Pattern(regexp = "[A-Za-z0-9._-]{3,}") String username,
                              @Email String email, String phone, String empId, String designation, String department,
                              String location, @NotBlank String role, String functionName, boolean scopeAll,
                              Set<String> scopeBus, Set<String> scopeUnits, Boolean active, LocalDate validUntil,
                              List<GrantDto> grants, String reason, String password) {}
    public record GrantDto(String permission, String mode, LocalDate until) {}
    public record UserCreated(Long id, String username, String temporaryPassword) {}
    public record RoleRequest(@NotBlank String label, String description, Set<String> permissions) {}
    public record AccessRequestDto(@NotBlank String name, @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{3,}") String username,
                                   @NotBlank @Email String email, String empId, String designation, String department,
                                   String phone, String bu, String unit, String role, @NotBlank String justification) {}

    public record PlantSidebarDto(Long id, String code, String name, boolean active, int order, String buCode, String city) {}
    public record BusinessUnitSidebarDto(String id, String code, String name, boolean active, int order, String alias, int plantCount) {}
    public record StorageLocationSidebarDto(Long id, String code, String name, String plantCode, String plantName, String storageType, boolean active, int order) {}
    public record MaterialTypeSidebarDto(String id, String code, String name, boolean active, int order, String category, String businessUnit, String department) {}

    public record MaterialTypeRequest(
            String id,
            String materialType,
            String sapCode,
            String description,
            String numberSeries,
            String dashboardCategory,
            String category,
            String businessUnit,
            String defaultDepartment,
            String department,
            Boolean active,
            Integer sortOrder) {}

    public record MaterialTypeResponse(
            String id,
            String materialType,
            String sapCode,
            String description,
            String numberSeries,
            String dashboardCategory,
            String category,
            String businessUnit,
            String defaultDepartment,
            String department,
            boolean active,
            int sortOrder) {

        public static MaterialTypeResponse from(com.unichem.inventory.domain.MaterialTypeMap m) {
            if (m == null) return null;
            String idStr = m.getId() != null ? String.valueOf(m.getId()) : m.getSapCode();
            return new MaterialTypeResponse(
                    idStr,
                    m.getSapCode(),
                    m.getSapCode(),
                    m.getDescription(),
                    m.getNumberSeries(),
                    m.getCategory(),
                    m.getCategory(),
                    m.getBusinessUnit(),
                    m.getDepartment(),
                    m.getDepartment(),
                    m.isActive(),
                    m.getSortOrder()
            );
        }
    }
    public record SidebarCountsDto(int plants, int businessUnits, int storageLocations, int materialTypes) {}
    public record SidebarResponseDto(
            List<PlantSidebarDto> plants,
            List<BusinessUnitSidebarDto> businessUnits,
            List<StorageLocationSidebarDto> storageLocations,
            List<MaterialTypeSidebarDto> materialTypes,
            SidebarCountsDto counts) {}

    public record ApiResponse<T>(boolean success, T data) {
        public static <T> ApiResponse<T> ok(T data) { return new ApiResponse<>(true, data); }
    }

    public record BusinessUnitRequest(
            Long id,
            Long organizationId,
            String name,
            String code,
            String description,
            String alsoKnownAs,
            String alias,
            Boolean active,
            Integer sortOrder) {}

    public record BusinessUnitDto(
            Long id,
            Long organizationId,
            String name,
            String code,
            String description,
            String alsoKnownAs,
            String alias,
            boolean active,
            int sortOrder,
            java.time.OffsetDateTime createdAt,
            java.time.OffsetDateTime updatedAt) {}

    public record PlantDto(
            Long id,
            String sapCode,
            String name,
            Long businessUnitId,
            String buCode,
            String city,
            boolean active,
            int sortOrder) {}

    public record StorageLocationRequest(
            Long id,
            String code,
            String name,
            String plantName,
            String storageType,
            Boolean active,
            Integer sortOrder) {}

    public record StorageLocationDto(
            Long id,
            String code,
            String name,
            String plantName,
            String storageType,
            boolean active,
            int sortOrder) {}

    public record MaterialGroupRequest(
            String sapCode,
            String description,
            String category,
            String department,
            String subCategory,
            Boolean active,
            Integer sortOrder) {}

    public record MaterialGroupDto(
            String sapCode,
            String description,
            String category,
            String department,
            String subCategory,
            boolean active,
            int sortOrder) {}

    public static class ResponsibleFunctionDto {
        private String v;
        private String name;
        @com.fasterxml.jackson.annotation.JsonAlias({"is_active", "isActive"})
        private Boolean active = true;
        private Integer sortOrder = 0;

        public ResponsibleFunctionDto() {}

        public ResponsibleFunctionDto(String value) {
            this.v = value;
            this.name = value;
            this.active = true;
            this.sortOrder = 0;
        }

        public ResponsibleFunctionDto(String name, String v, Boolean active, Integer sortOrder) {
            this.name = name != null ? name : v;
            this.v = v != null ? v : name;
            this.active = active != null ? active : Boolean.TRUE;
            this.sortOrder = sortOrder != null ? sortOrder : 0;
        }

        public String getV() { return v != null && !v.isBlank() ? v : name; }
        public void setV(String v) { this.v = v; if (this.name == null || this.name.isBlank()) this.name = v; }
        public String getName() { return name != null && !name.isBlank() ? name : v; }
        public void setName(String name) { this.name = name; if (this.v == null || this.v.isBlank()) this.v = name; }
        public Boolean getActive() { return active != null ? active : Boolean.TRUE; }
        public boolean isActive() { return !Boolean.FALSE.equals(active); }
        public void setActive(Boolean active) { this.active = active != null ? active : Boolean.TRUE; }
        public Integer getSortOrder() { return sortOrder != null ? sortOrder : 0; }
        public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder != null ? sortOrder : 0; }

        public String name() { return getName(); }
        public String v() { return getV(); }
        public boolean active() { return isActive(); }
        public int sortOrder() { return getSortOrder(); }
    }

    public static class ActionTypeDto {
        private String v;
        private String name;
        @com.fasterxml.jackson.annotation.JsonAlias({"is_active", "isActive"})
        private Boolean active = true;
        private Integer sortOrder = 0;

        public ActionTypeDto() {}

        public ActionTypeDto(String value) {
            this.v = value;
            this.name = value;
            this.active = true;
            this.sortOrder = 0;
        }

        public ActionTypeDto(String name, String v, Boolean active, Integer sortOrder) {
            this.name = name != null ? name : v;
            this.v = v != null ? v : name;
            this.active = active != null ? active : Boolean.TRUE;
            this.sortOrder = sortOrder != null ? sortOrder : 0;
        }

        public String getV() { return v != null && !v.isBlank() ? v : name; }
        public void setV(String v) { this.v = v; if (this.name == null || this.name.isBlank()) this.name = v; }
        public String getName() { return name != null && !name.isBlank() ? name : v; }
        public void setName(String name) { this.name = name; if (this.v == null || this.v.isBlank()) this.v = name; }
        public Boolean getActive() { return active != null ? active : Boolean.TRUE; }
        public boolean isActive() { return !Boolean.FALSE.equals(active); }
        public void setActive(Boolean active) { this.active = active != null ? active : Boolean.TRUE; }
        public Integer getSortOrder() { return sortOrder != null ? sortOrder : 0; }
        public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder != null ? sortOrder : 0; }

        public String name() { return getName(); }
        public String v() { return getV(); }
        public boolean active() { return isActive(); }
        public int sortOrder() { return getSortOrder(); }
    }

    public record ResponsiblePersonDto(
            Long id,
            String name,
            String functionName,
            String email,
            boolean active,
            int sortOrder) {}

    public record HierarchyPlantDto(Long id, String name, String sapCode, Long businessUnitId, boolean active) {}

    public record HierarchyBusinessUnitDto(
            Long id,
            String name,
            String description,
            String alsoKnownAs,
            boolean active,
            List<HierarchyPlantDto> plants) {}

    public record OrganizationHierarchyDto(
            Long organizationId,
            String organizationName,
            List<HierarchyBusinessUnitDto> businessUnits) {}

    public record AutomaticImportConfigRequest(
            Long organizationId,
            String configuredFolderPath,
            String configuredFileName,
            String configuredFilePath,
            Integer importFrequencyHours,
            String importMode,
            Boolean enabled,
            Boolean skipUnchangedFile,
            String scopeBuCode,
            String scopePlantName) {}

    public record AutomaticImportConfigDto(
            Long id,
            Long organizationId,
            boolean enabled,
            String configuredFolderPath,
            String configuredFileName,
            String configuredFilePath,
            int importFrequencyHours,
            String importMode,
            boolean skipUnchangedFile,
            String scopeBuCode,
            String scopePlantName,
            java.time.OffsetDateTime firstExecutionAt,
            java.time.OffsetDateTime lastExecutionAt,
            java.time.OffsetDateTime lastSuccessfulImportAt,
            java.time.OffsetDateTime nextExecutionAt,
            String lastImportStatus,
            String lastImportMessage,
            java.time.OffsetDateTime createdAt,
            java.time.OffsetDateTime updatedAt,
            String createdBy,
            String updatedBy) {}

    public record AutomaticImportStatusDto(
            boolean enabled,
            String status,
            String configuredFolderPath,
            String configuredFileName,
            String configuredFilePath,
            int importFrequencyHours,
            String importMode,
            java.time.OffsetDateTime firstExecutionAt,
            java.time.OffsetDateTime lastExecutionAt,
            java.time.OffsetDateTime lastSuccessfulImportAt,
            java.time.OffsetDateTime nextExecutionAt,
            String lastImportMessage) {}

    public record ImportHistoryDto(
            Long id,
            Long configurationId,
            String fileName,
            String filePath,
            long fileSize,
            java.time.OffsetDateTime fileModifiedAt,
            String importType,
            java.time.OffsetDateTime importStartedAt,
            java.time.OffsetDateTime importCompletedAt,
            int totalRecords,
            int successfulRecords,
            int failedRecords,
            int addedRecords,
            int updatedRecords,
            String status,
            String errorMessage,
            String executedBy,
            long executionDuration) {}

    // ---------- Multi-level PDF & Live Preview Report DTOs ----------
    public record ReportFilterRequest(
            String reportType,
            String repType,
            String bu,
            String selectedBu,
            List<String> bus,
            List<String> selectedBus,
            String plant,
            List<String> units,
            List<String> selectedUnits,
            List<String> plants,
            String dataScope,
            String cat,
            String status,
            String dept,
            String loc,
            String q,
            Double minValue,
            Map<String, Boolean> sections,
            List<String> sectionList,
            Integer topN,
            String preparedBy) {}

    public record ReportMetricsDto(
            int n,
            int batches,
            int batchCount,
            int mats,
            int materials,
            double v,
            double totalValue,
            double u,
            double unrestrictedValue,
            int uN,
            int unrestrictedBatchCount,
            double q,
            double qualityValue,
            int qN,
            int qualityBatchCount,
            double b,
            double blockedValue,
            int bN,
            int blockedBatchCount,
            double aged,
            double agedValue,
            int agedN,
            int agedBatches,
            double exp,
            double expiryValue,
            int expN,
            int expiryBatches,
            double expd,
            double expiredValue,
            int expdN,
            int expiredBatches,
            double cons,
            double consumablesValue,
            int consN,
            int consumablesBatches,
            double idle,
            double idleValue,
            int idleN,
            int idleBatches,
            int exc,
            int exceptionCount,
            double excV,
            double exceptionValue,
            int p1,
            int p2,
            int p3,
            int openActions,
            int overdueActions,
            int totalActions) {}

    public record ReportActionCountsDto(
            int open,
            int od,
            int overdue,
            int closed,
            int total) {}

    public record BuSummaryRowDto(
            String bu,
            String desc,
            String description,
            int unitsCount,
            ReportMetricsDto agg,
            ReportActionCountsDto ac) {}

    public record UnitSummaryRowDto(
            String kind,
            String bu,
            String unit,
            String sap,
            String sapCode,
            String city,
            ReportMetricsDto agg,
            ReportActionCountsDto ac) {}

    public record ReportTotalSummaryDto(
            int buCount,
            int unitsCount,
            ReportMetricsDto agg,
            ReportActionCountsDto ac) {}

    public record ReportSummaryResponseDto(
            String reportType,
            String selectedBu,
            List<String> selectedBus,
            List<String> selectedUnits,
            String dataScope,
            String preparedBy,
            String generatedAt,
            String companyName,
            String companyShort,
            String syncSource,
            Thresholds thresholds,
            List<String> activeBus,
            List<String> activeUnits,
            Map<String, Boolean> sections,
            int topN,
            ReportTotalSummaryDto totalSummary,
            List<BuSummaryRowDto> buSummaryRows,
            List<UnitSummaryRowDto> unitSummaryRows,
            List<Map<String, Object>> byCategory,
            List<Map<String, Object>> agingBuckets,
            List<CalcItem> expiryBatches,
            List<CalcItem> slowMovingBatches,
            List<Map<String, Object>> consumablesByDept,
            Map<String, Object> yearwise,
            List<Map<String, Object>> openActions,
            List<Map<String, Object>> unitDetails) {}

    // ---------- Inventory by Category Screen DTOs ----------
    public record CategorySummaryItemDto(
            String category,
            String c,
            String shortCode,
            int materialCount,
            int mats,
            int batchCount,
            int n,
            double unrestrictedValue,
            double u,
            double qualityValue,
            double q,
            double blockedValue,
            double b,
            double totalValue,
            double v,
            double agedOver180DaysValue,
            double agedValue,
            double aged,
            double expiryUnder180DaysValue,
            double expiryValue,
            double exp) {}

    public record CategorySummaryTotalsDto(
            int totalMaterials,
            int materialCount,
            int mats,
            int totalBatches,
            int batchCount,
            int n,
            double totalUnrestrictedValue,
            double unrestrictedValue,
            double u,
            double totalQualityValue,
            double qualityValue,
            double q,
            double totalBlockedValue,
            double blockedValue,
            double b,
            double totalInventoryValue,
            double totalValue,
            double v,
            double totalAgedOver180DaysValue,
            double agedOver180DaysValue,
            double agedValue,
            double aged,
            double totalExpiryUnder180DaysValue,
            double expiryUnder180DaysValue,
            double expiryValue,
            double exp) {}

    public record InventoryRecordCountsDto(
            long totalRecords,
            long visibleRecords,
            long hiddenRecords,
            long totalDatabaseRecords,
            int inactivePlantCount,
            String displayText,
            long unrestrictedBatchCount,
            long qualityBatchCount,
            long blockedBatchCount) {
        public InventoryRecordCountsDto(
                long totalRecords,
                long visibleRecords,
                long hiddenRecords,
                long totalDatabaseRecords,
                int inactivePlantCount,
                String displayText) {
            this(totalRecords, visibleRecords, hiddenRecords, totalDatabaseRecords, inactivePlantCount, displayText, 0L, 0L, 0L);
        }
    }

    public record InventoryCategorySummaryResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            String syncSource,
            int agingThresholdDays,
            int expiryThresholdDays,
            long totalRecordCount,
            long visibleRecordCount,
            long hiddenRecordCount,
            String recordCountText,
            InventoryRecordCountsDto recordCounts,
            List<CategorySummaryItemDto> categorySummaries,
            CategorySummaryTotalsDto overallTotals) {}

    // ---------- Stock Status Screen DTOs ----------
    public record StockStatusCardDto(
            String status,
            String label,
            double value,
            double v,
            long batchCount,
            long n,
            double percentageOfTotalValue,
            double percentage) {}

    public record CategoryStatusBreakdownDto(
            String category,
            String c,
            String shortCode,
            int materialCount,
            int mats,
            long batchCount,
            long n,
            long unrestrictedBatchCount,
            long uN,
            long qualityBatchCount,
            long qN,
            long blockedBatchCount,
            long bN,
            double unrestrictedQty,
            double qualityQty,
            double blockedQty,
            double totalQty,
            double unrestrictedValue,
            double u,
            double qualityValue,
            double q,
            double blockedValue,
            double b,
            double totalValue,
            double v) {}

    public record StockStatusSummaryResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            String syncSource,
            long totalInventoryRecords,
            long totalRecordCount,
            long visibleRecordCount,
            long hiddenRecordCount,
            long inactivePlantRecordCount,
            String recordCountText,
            InventoryRecordCountsDto recordCounts,
            double totalStockValue,
            long totalBatchCount,
            double unrestrictedValue,
            long unrestrictedBatchCount,
            double unrestrictedPercentage,
            double qualityValue,
            long qualityBatchCount,
            double qualityPercentage,
            double blockedValue,
            long blockedBatchCount,
            double blockedPercentage,
            StockStatusCardDto overallStock,
            StockStatusCardDto unrestricted,
            StockStatusCardDto quality,
            StockStatusCardDto blocked,
            List<StockStatusCardDto> cards,
            List<CategoryStatusBreakdownDto> categoryBreakdowns,
            CategoryStatusBreakdownDto overallTotals) {}

    // ---------- Inventory Aging Screen DTOs ----------
    public record AgingBucketSummaryDto(
            String bucket,
            String b,
            int index,
            int i,
            long recordCount,
            long batchCount,
            long n,
            double totalValue,
            double inventoryValue,
            double value,
            double v,
            double percentageOfTotal,
            double percentage) {}

    public record AgingCategorySummaryDto(
            String category,
            String c,
            String shortCode,
            long batchCount,
            long n,
            double agedValue,
            double value,
            double v,
            double restrictedValue,
            double restricted,
            long restrictedBatchCount,
            long highValueItemCount,
            long highValueCount,
            double highValueTotal) {}

    public record AgingDetailItemDto(
            Long id,
            String itemKey,
            String bu,
            String plant,
            String name,
            String description,
            String code,
            String matType,
            String category,
            String shortCategory,
            String dept,
            String subCat,
            String storageLoc,
            String batch,
            String uom,
            double qty,
            double quantity,
            double unrestrictedQty,
            double qualityQty,
            double blockedQty,
            double unitCost,
            double value,
            double uVal,
            double qVal,
            double bVal,
            List<String> statuses,
            String stockStatus,
            boolean restricted,
            boolean highValue,
            java.time.LocalDate receiptDate,
            java.time.LocalDate lying,
            java.time.LocalDate lyingSince,
            Integer age,
            String bucket,
            java.time.LocalDate mfgDate,
            java.time.LocalDate expiryDate,
            String dateType,
            Integer rsl,
            String band,
            java.time.LocalDate lastIssueDate,
            Integer dsi,
            String movement,
            String consStatus,
            List<String> flags,
            int score,
            String prio,
            String priority,
            String responsibleFunction,
            String suggestedFunction,
            String suggestedActionType,
            String requiredAction,
            String actionId,
            String actionStage,
            String actionPerson,
            java.time.LocalDate actionTargetDate,
            boolean hasOpenAction) {}

    public record AgingDetailPageDto(
            List<AgingDetailItemDto> items,
            List<AgingDetailItemDto> content,
            int page,
            int size,
            long totalElements,
            long managementDetailCount,
            int totalPages,
            double totalValue,
            String selectedBucket,
            String selectedLens,
            String selectedCategory) {}

    public record InventoryAgingSummaryResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            String syncSource,
            int agingThresholdDays,
            double highValueThreshold,
            String selectedCategory,
            String selectedLens,
            String selectedBucket,
            long totalInventoryRecords,
            long totalRecordCount,
            long visibleRecordCount,
            long hiddenRecordCount,
            long inactivePlantRecordCount,
            long managementDetailCount,
            double managementDetailTotalValue,
            String recordCountText,
            InventoryRecordCountsDto recordCounts,
            double totalAgingScopeValue,
            long totalAgingScopeCount,
            double totalAgedOver180Value,
            long totalAgedOver180Count,
            double totalRestrictedAgedOver180Value,
            long totalHighValueAgedOver180Count,
            List<AgingBucketSummaryDto> buckets,
            List<AgingCategorySummaryDto> categorySummaries,
            AgingCategorySummaryDto categoryTotals,
            AgingDetailPageDto detailPage) {}

    // ---------- Expiry Monitoring Screen DTOs ----------
    public record ExpiryBandSummaryDto(
            String band,
            String b,
            String code,
            String label,
            int index,
            int i,
            long count,
            long batchCount,
            long n,
            double value,
            double totalValue,
            double v,
            double percentageOfTotal,
            double percentage) {}

    public record ExpiryMonitoringItemDto(
            Long id,
            String itemKey,
            String bu,
            String plant,
            String name,
            String materialDescription,
            String description,
            String code,
            String materialCode,
            String matType,
            String category,
            String shortCategory,
            String dept,
            String subCat,
            String storageLoc,
            String batch,
            String uom,
            double qty,
            double quantity,
            double unrestrictedQty,
            double qualityQty,
            double blockedQty,
            double unitCost,
            double value,
            double uVal,
            double qVal,
            double bVal,
            List<String> statuses,
            String stockStatus,
            boolean restricted,
            java.time.LocalDate receiptDate,
            java.time.LocalDate lying,
            java.time.LocalDate lyingSince,
            Integer age,
            String bucket,
            java.time.LocalDate mfgDate,
            java.time.LocalDate expiryDate,
            java.time.LocalDate monitoringDate,
            String dateType,
            String monitoringDateType,
            Integer rsl,
            Integer remainingDays,
            String band,
            String shelfLifeBand,
            java.time.LocalDate lastIssueDate,
            Integer dsi,
            String movement,
            String consStatus,
            List<String> flags,
            int score,
            String prio,
            String priority,
            String actionPlan,
            String responsible,
            String responsibleFunction,
            String responsiblePerson,
            java.time.LocalDate targetCompletion,
            java.time.LocalDate targetDate,
            String actionId,
            String actionStage,
            String actionType,
            boolean hasActionPlan,
            String suggestedFunction,
            String suggestedActionType,
            String suggestedActionPlan) {}

    public record ExpiryMonitoringPageDto(
            List<ExpiryMonitoringItemDto> items,
            List<ExpiryMonitoringItemDto> content,
            int page,
            int size,
            long totalElements,
            long monitoringBatchCount,
            int totalPages,
            double totalValue,
            double monitoringTotalValue,
            String selectedBand,
            String selectedCategory) {}

    public record ExpiryMonitoringSummaryResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            String syncSource,
            int expiryThresholdDays,
            String selectedBand,
            String selectedCategory,
            long totalInventoryRecords,
            long totalRecordCount,
            long visibleRecordCount,
            long hiddenRecordCount,
            long inactivePlantRecordCount,
            String recordCountText,
            InventoryRecordCountsDto recordCounts,
            long monitoringBatchCount,
            double monitoringTotalValue,
            ExpiryBandSummaryDto totalExpiry180,
            ExpiryBandSummaryDto alreadyExpired,
            ExpiryBandSummaryDto within30Days,
            ExpiryBandSummaryDto within31To90Days,
            ExpiryBandSummaryDto within91To180Days,
            ExpiryBandSummaryDto withoutActionPlan,
            List<ExpiryBandSummaryDto> bandCards,
            ExpiryMonitoringPageDto monitoringPage) {}

    // ---------- Consumables Screen DTOs ----------
    public record ConsumableDepartmentSummaryDto(
            String department,
            String dp,
            String label,
            String scope,
            long itemCount,
            long n,
            double totalQuantity,
            double q,
            double stockValue,
            double v,
            long idleCount,
            long idle,
            long agingOver90Count,
            long a90N,
            double agingOver90Value,
            double a90V,
            long agingOver180Count,
            long a180N,
            double agingOver180Value,
            double a180V,
            long longLyingOver365Count,
            long llN,
            double longLyingOver365Value,
            double llV,
            long nonMovingItemCount,
            long nmN,
            double nonMovingValue) {}

    public record ConsumableKpiSummaryDto(
            long itemCount,
            long shown,
            long preTopCount,
            long preTop,
            long baseCount,
            long baseN,
            double stockValue,
            double shownVal,
            double baseValue,
            double percentage,
            long shownPct,
            long highValueCount,
            long hvN,
            double highValueValue,
            double hvV,
            double highValuePercentage,
            long hvPct,
            long classACount,
            long aN,
            long classBCount,
            long bN,
            long classCCount,
            long cN,
            double classAValue,
            double classAValuePercentage,
            long aPct,
            long idleHighCostCount,
            long idleAN,
            double idleHighCostValue,
            double idleAV,
            Map<String, Long> valueBandCounts,
            Map<String, Long> abcCounts) {}

    public record ConsumableItemDto(
            Long id,
            String itemKey,
            String bu,
            String plant,
            String name,
            String itemDescription,
            String description,
            String code,
            String materialCode,
            String matType,
            String category,
            String department,
            String dept,
            String subCategory,
            String subCat,
            String storageLoc,
            String batch,
            String uom,
            double currentStock,
            double qty,
            double unrestrictedQty,
            double qualityQty,
            double blockedQty,
            double unitCost,
            double stockValue,
            double value,
            double uVal,
            double qVal,
            double bVal,
            List<String> statuses,
            String stockStatus,
            String abcClass,
            java.time.LocalDate receiptGrnDate,
            java.time.LocalDate receiptDate,
            java.time.LocalDate lyingSince,
            java.time.LocalDate lying,
            Integer inventoryAge,
            Integer age,
            String bucket,
            java.time.LocalDate lastIssueDate,
            Integer daysSinceIssue,
            Integer dsi,
            Integer idle,
            String movement,
            String status,
            String consStatus,
            List<String> flags,
            int score,
            String prio,
            String action,
            String actionPlan,
            String responsible,
            String responsibleFunction,
            String responsiblePerson,
            java.time.LocalDate targetDate,
            String actionId,
            String actionStage,
            boolean hasOpenAction,
            String remarks) {}

    public record ConsumablePageDto(
            List<ConsumableItemDto> content,
            List<ConsumableItemDto> items,
            int pageNumber,
            int page,
            int pageSize,
            int size,
            long totalElements,
            int totalPages,
            double totalStockValue,
            String selectedDepartment,
            String selectedStatus,
            String selectedValueBand,
            String selectedAbcClass,
            String selectedShow,
            String selectedSortBy,
            ConsumableKpiSummaryDto kpiSummary) {}

    public record ConsumablesSummaryResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            String syncSource,
            int consAgingDays,
            int longLyingDays,
            int nonMovingDays,
            double highValueThreshold,
            long totalInventoryRecords,
            long totalRecordCount,
            long visibleRecordCount,
            long hiddenRecordCount,
            long inactivePlantRecordCount,
            String recordCountText,
            InventoryRecordCountsDto recordCounts,
            long totalConsumableItems,
            double totalConsumableValue,
            ConsumableDepartmentSummaryDto allDepartments,
            List<ConsumableDepartmentSummaryDto> departmentSummaries,
            ConsumableKpiSummaryDto kpiSummary,
            ConsumablePageDto itemPage) {}

    // ---------- Identification & Prioritization DTOs ----------
    public record AlertExceptionSummaryDto(
            String alertType,
            String key,
            String title,
            String label,
            long count,
            long n,
            double value,
            double v,
            String priority,
            String severity) {}

    public record PriorityLevelSummaryDto(
            String priority,
            long count,
            long n,
            double value,
            double v) {}

    public record PriorityExceptionItemDto(
            Long id,
            String itemKey,
            String priority,
            String prio,
            int score,
            String material,
            String name,
            String materialCode,
            String code,
            String batch,
            String bu,
            String unit,
            String plant,
            String storageLoc,
            String category,
            String matType,
            String exceptionType,
            String primaryFlag,
            int exceptionCount,
            int additionalExceptionCount,
            int totalExceptionCount,
            String exceptionLabel,
            List<String> exceptionTypes,
            List<String> flags,
            List<String> realFlags,
            double value,
            double qty,
            String uom,
            Integer age,
            Integer rsl,
            String fefoStatus,
            String owner,
            String fn,
            String ownerFunction,
            String ownerPerson,
            String actionId,
            String actionPlan,
            String actionStage,
            java.time.LocalDate actionTargetDate,
            boolean owned,
            String suggestedFunction,
            String suggestedActionType,
            String suggestedActionPlan,
            CalcItem item) {}

    public record PriorityExceptionPageDto(
            List<PriorityExceptionItemDto> content,
            List<PriorityExceptionItemDto> items,
            int pageNumber,
            int page,
            int pageSize,
            int size,
            long totalElements,
            int totalPages,
            double totalAtRiskValue,
            String selectedPriority,
            String selectedAlertType) {}

    public record FifoFefoComplianceDto(
            double compliancePercentage,
            double pct,
            long compliantCount,
            long ok,
            long exceptionCount,
            long fail,
            long notApplicableCount,
            long na,
            long totalApplicableCount,
            long totalEvaluatedCount,
            double exceptionValue,
            double targetPercentage) {}

    public record IdentificationPrioritizationResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            Thresholds thresholds,
            long totalExceptionCount,
            double totalExceptionValue,
            long p1Count,
            double p1Value,
            long p2Count,
            double p2Value,
            long p3Count,
            double p3Value,
            List<AlertExceptionSummaryDto> alerts,
            List<PriorityLevelSummaryDto> prioritySummary,
            PriorityExceptionPageDto priorityExceptions,
            List<PriorityExceptionItemDto> topExceptions,
            FifoFefoComplianceDto fifoFefoCompliance,
            FifoFefoComplianceDto fefo) {}

    // ---------- Ownership -> Action -> Closure Dashboard DTOs ----------
    public record OwnershipActionClosureSummaryDto(
            long awaitingOwner,
            long awaiting,
            long owned,
            long inAction,
            long overdueEscalated,
            long overdue,
            long dueWithin7Days,
            long closedThisMonth,
            long closedMtd,
            long totalClosed,
            long closed,
            long totalOpen,
            long open,
            long totalActions,
            double closureRate,
            long closureRateRounded) {}

    public record OwnershipByFunctionDto(
            String function,
            String fn,
            String functionName,
            long open,
            long overdue,
            long closed,
            long total,
            long load,
            double loadPercentage) {}

    public record UpcomingActionDto(
            String id,
            String itemKey,
            String bu,
            String buCode,
            String plant,
            String code,
            String name,
            String batch,
            String matType,
            java.math.BigDecimal valueAtRaise,
            String exception,
            String actionType,
            String plan,
            String action,
            String priority,
            String functionName,
            String person,
            String owner,
            java.time.LocalDate createdDate,
            java.time.LocalDate targetDate,
            String stage,
            String remarks,
            Integer daysLeft,
            boolean overdue,
            boolean escalatedToPlantHead,
            String escalationLevel,
            String escalation,
            String status,
            boolean canUpdate,
            boolean canClose) {}

    public record OwnershipActionClosureDashboardDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            String plant,
            OwnershipActionClosureSummaryDto summary,
            OwnershipActionClosureSummaryDto pipeline,
            List<OwnershipByFunctionDto> ownershipByFunction,
            List<OwnershipByFunctionDto> byFunction,
            List<UpcomingActionDto> upcomingActions,
            List<UpcomingActionDto> upcoming) {}

    // ---------- Business Unit-wise Comparison DTOs ----------
    public record BusinessUnitComparisonRowDto(
            Long businessUnitId,
            String businessUnitCode,
            String businessUnitName,
            String key,
            int unitsCount,
            long batches,
            long n,
            double totalValue,
            double v,
            double share,
            double unrestrictedValue,
            double u,
            double qualityValue,
            double q,
            double blockedValue,
            double b,
            double agedOver180Value,
            double aged,
            double expiryWithin180Value,
            double exp,
            double expiredValue,
            double expd,
            double consumablesValue,
            double cons,
            long exceptions,
            long exc,
            long openActions,
            long open,
            long overdueActions,
            long overdue,
            String displayOpenOverdue) {}

    public record BusinessUnitComparisonResponseDto(
            String organizationName,
            String organizationShortName,
            String scopeTitle,
            String level,
            String bu,
            Long businessUnitId,
            String plant,
            Thresholds thresholds,
            List<BusinessUnitComparisonRowDto> businessUnits,
            List<BusinessUnitComparisonRowDto> rows,
            BusinessUnitComparisonRowDto total,
            BusinessUnitComparisonRowDto totalRow) {}
}
