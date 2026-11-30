package com.unichem.inventory.service;

import com.unichem.inventory.domain.*;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.ActionItemRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import com.unichem.inventory.web.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Stream;

import static com.unichem.inventory.domain.Constants.*;

@Service
@RequiredArgsConstructor
public class InventoryService {
    private final InventoryItemRepository repo;
    private final ActionItemRepository actions;
    private final CalcService calc;
    private final SettingsService settings;
    private final CurrentUserService current;
    private final MasterLookup lookup;
    private final AuditService audit;
    private final DataQualityService dataQuality;
    private final CalculationCache calcCache = CalculationCache.INSTANCE;

    /** The 6 goods categories shown on the Inventory by Category screen (all MAT_TYPES except Consumable). */
    public static final List<String> GOODS_CATEGORIES = List.of(
            "Raw Material",
            "Intermediate",
            "Semi-Finished Goods",
            "Finished Goods",
            "Recovered Solvent",
            "Packing Material"
    );

    /** Filters used by every analysis page. */
    public record Filter(String bu, String plant, String cat, String status, String dept, String loc, String q, Double minValue, LocalDate from, LocalDate to) {
        public Filter(String bu, String plant, String cat, String status, String dept, String loc, String q, Double minValue) {
            this(bu, plant, cat, status, dept, loc, q, minValue, null, null);
        }
        static boolean all(String v) { return v == null || v.isBlank() || "All".equalsIgnoreCase(v.trim()); }
        public boolean test(CalcItem x) {
            if (!all(bu) && (x.bu() == null || !bu.trim().equalsIgnoreCase(x.bu().trim()))) return false;
            if (!all(plant) && (x.plant() == null || !plant.trim().equalsIgnoreCase(x.plant().trim()))) return false;
            if (!all(cat)) {
                String c = cat.trim();
                if ("Goods".equalsIgnoreCase(c)) {
                    if ("Consumable".equalsIgnoreCase(x.matType())) return false;
                } else {
                    String shortMatch = SHORT.entrySet().stream()
                            .filter(e -> e.getValue().equalsIgnoreCase(c))
                            .map(Map.Entry::getKey)
                            .findFirst()
                            .orElse(c);
                    if (x.matType() == null || (!c.equalsIgnoreCase(x.matType().trim()) && !shortMatch.equalsIgnoreCase(x.matType().trim()))) {
                        return false;
                    }
                }
            }
            if (!all(status)) {
                String s = status.trim();
                if (x.statuses() == null || x.statuses().stream().noneMatch(st -> st != null && st.equalsIgnoreCase(s))) {
                    return false;
                }
            }
            if (!all(dept) && (x.dept() == null || !dept.trim().equalsIgnoreCase(x.dept().trim()))) return false;
            if (!all(loc) && (x.storageLoc() == null || !loc.trim().equalsIgnoreCase(x.storageLoc().trim()))) return false;
            if (q != null && !q.isBlank()) {
                String needle = q.trim().toLowerCase();
                String hay = String.join(" ", Stream.of(x.code(), x.name(), x.batch(), x.storageLoc(), x.subCat(), x.dept(), x.plant(), x.matType())
                        .map(s -> s == null ? "" : s).toList()).toLowerCase();
                if (!hay.contains(needle)) return false;
            }
            if (minValue != null && x.value() < minValue) return false;
            if (from != null && (x.receiptDate() == null || x.receiptDate().isBefore(from))) return false;
            if (to != null && (x.receiptDate() == null || x.receiptDate().isAfter(to))) return false;
            return true;
        }
    }

    /** Backend-owned Visibility consumable KPIs, aggregated entirely in PostgreSQL. */
    public record ConsumableKpis(long agingCount, double agingValue, long lyingCount, double lyingValue) {}

    /** Returns current system thresholds (agingDays, expiryDays, highValue, etc.). */
    public Thresholds thresholds() {
        return settings.thresholds();
    }

    /**
     * Computes Consumable Aging and Consumables Lying from inventory rows visible to the caller.
     * Every dashboard filter (BU, plant, category, stock status, department, location, search,
     * minimum value and receipt-date range) is pushed into the database aggregation.
     */
    @Transactional(readOnly = true)
    public ConsumableKpis consumableKpis(Filter f, Thresholds t) {
        if (f != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }

        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        boolean unrestrictedScope = current.allowedPlants() == null;

        String bu = filterValue(f == null ? null : f.bu());
        String plant = filterValue(f == null ? null : f.plant());
        String cat = filterValue(f == null ? null : f.cat());
        if (cat != null) {
            String category = cat;
            cat = SHORT.entrySet().stream()
                    .filter(e -> e.getValue().equalsIgnoreCase(category))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(category);
        }
        boolean catGoods = cat != null && "Goods".equalsIgnoreCase(cat);
        String status = filterValue(f == null ? null : f.status());
        String dept = filterValue(f == null ? null : f.dept());
        String loc = filterValue(f == null ? null : f.loc());
        String q = f == null || f.q() == null || f.q().isBlank() ? null : f.q().trim();
        Double minValue = f == null ? null : f.minValue();
        String fromDate = f == null || f.from() == null ? null : f.from().toString();
        String toDate = f == null || f.to() == null ? null : f.to().toString();

        Object[] row = repo.aggregateConsumableKpis(
                LocalDate.now(), t.agingDays(), t.longLyingDays(), t.nonMovingDays(),
                bu, plant, cat, catGoods, status, dept, loc, q, minValue, fromDate, toDate,
                withPlantSentinel(visible), withPlantSentinel(inactive), unrestrictedScope);

        if (row == null) {
            return new ConsumableKpis(0L, 0D, 0L, 0D);
        }
        // Spring Data may return either [c1,c2,c3,c4] or [[c1,c2,c3,c4]] for a native scalar query.
        Object[] values = row.length == 1 && row[0] instanceof Object[] nested ? nested : row;
        if (values.length < 4) {
            return new ConsumableKpis(0L, 0D, 0L, 0D);
        }
        return new ConsumableKpis(longValue(values[0]), doubleValue(values[1]), longValue(values[2]), doubleValue(values[3]));
    }

    /** Null/All/blank filters are sent to SQL as NULL so they do not narrow the aggregate. */
    private static String filterValue(String v) {
        return v == null || v.isBlank() || "All".equalsIgnoreCase(v.trim()) ? null : v.trim();
    }

    /** Empty IN-lists are invalid in PostgreSQL; a sentinel keeps the generated SQL valid and matches no plant. */
    private static List<String> withPlantSentinel(Collection<String> plants) {
        List<String> values = plants == null ? new ArrayList<>() : new ArrayList<>(plants);
        if (values.isEmpty()) {
            values.add("__NO_PLANT__");
        }
        return values;
    }

    private static long longValue(Object v) {
        return v instanceof Number n ? n.longValue() : 0L;
    }

    private static double doubleValue(Object v) {
        return v instanceof Number n ? n.doubleValue() : 0D;
    }

    /**
     * Resolves a Business Unit code from either explicit `bu` string or `businessUnitId`
     * using existing master data. Supports drill-down by businessUnitId or bu code.
     */
    public String resolveBu(String bu, Long businessUnitId) {
        if (bu != null && !bu.isBlank() && !"All".equalsIgnoreCase(bu.trim())) {
            return bu.trim();
        }
        if (businessUnitId == null) {
            return bu;
        }
        MasterLookup.Ctx ctx = lookup.ctx();
        if (ctx != null && ctx.bus() != null) {
            for (BusinessUnit b : ctx.bus()) {
                if (businessUnitId.equals(b.getId())) {
                    return b.getCode();
                }
            }
        }
        throw new NotFoundException("Business Unit " + businessUnitId + " not found");
    }

    /** All records the user may see (data scope + active plants), calculated as of today. */
    @Transactional(readOnly = true)
    public List<CalcItem> calculated(Filter f) {
        if (f != null && f.bu() != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && f.plant() != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }

        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        List<CalcItem> base = calculatedBase();

        // Security scope is always applied after the shared cache is read; cached rows are never
        // returned directly to a caller. Filters are applied here too, so they are near-instant.
        return base.stream()
                .filter(x -> visible.contains(x.plant()) || (!inactive.contains(x.plant()) && allowed == null))
                .filter(x -> f == null || f.test(x))
                .toList();
    }

    /** Fills the shared cache ahead of the first user request. */
    @Transactional(readOnly = true)
    public void warmCache() {
        calculatedBase();
    }

    private List<CalcItem> calculatedBase() {
        Thresholds t = settings.thresholds();
        Object[] fp = repo.inventoryFingerprint();
        // Spring Data may wrap scalar rows once more in an Object[].
        Object[] fingerprint = fp == null ? new Object[0]
                : fp.length == 1 && fp[0] instanceof Object[] nested ? nested : fp;
        CalculationCache.Key key = new CalculationCache.Key(LocalDate.now(), t,
                fingerprint.length > 0 && fingerprint[0] instanceof Number n ? n.longValue() : 0L,
                fingerprint.length > 1 ? (OffsetDateTime) fingerprint[1] : null);

        return calcCache.get(key, () -> {
            MasterLookup.Ctx ctx = lookup.ctx();
            return repo.findAll().stream()
                    .map(i -> calc.calc(i, t, ctx))
                    .toList();
        });
    }

    /** Hidden inactive-plant records inside the current user's scope (cheap count query). */
    @Transactional(readOnly = true)
    public long hiddenRecordCount() {
        Set<String> inactive = current.inactivePlants();
        if (inactive.isEmpty()) return 0L;
        Set<String> allowed = current.allowedPlants();
        if (allowed != null) {
            inactive = new HashSet<>(inactive);
            inactive.retainAll(allowed);
        }
        return inactive.isEmpty() ? 0L : repo.countByPlantIn(inactive);
    }

    /** Dynamic record counts: total active/visible records, filtered visible records, and hidden inactive-plant records. */
    @Transactional(readOnly = true)
    public InventoryRecordCountsDto recordCounts(Filter f) {
        if (f != null && f.bu() != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && f.plant() != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();

        List<InventoryItem> allRows = repo.findAll();
        long totalDatabaseRecords = allRows.size();
        long hiddenRecords = 0;
        List<CalcItem> activeScopeItems = new ArrayList<>();

        for (InventoryItem item : allRows) {
            String p = item.getPlant();
            boolean inUserAllowedScope = (allowed == null || allowed.contains(p));
            if (inactive.contains(p)) {
                if (inUserAllowedScope) {
                    hiddenRecords++;
                }
            } else if (visible.contains(p) || allowed == null) {
                activeScopeItems.add(calc.calc(item, t, ctx));
            }
        }

        // Scope filter (BU / Plant only) determines the denominator "totalRecords" in "<visible> of <total> records"
        Filter scopeOnlyFilter = (f == null) ? null : new Filter(f.bu(), f.plant(), null, null, null, null, null, null, null, null);
        long totalRecords = activeScopeItems.stream()
                .filter(x -> scopeOnlyFilter == null || scopeOnlyFilter.test(x))
                .count();
        List<CalcItem> filteredItems = activeScopeItems.stream()
                .filter(x -> f == null || f.test(x))
                .toList();
        long visibleRecords = filteredItems.size();
        long uBatches = filteredItems.stream().filter(x -> x.unrestrictedQty() > 0).count();
        long qBatches = filteredItems.stream().filter(x -> x.qualityQty() > 0).count();
        long bBatches = filteredItems.stream().filter(x -> x.blockedQty() > 0).count();

        String displayText = hiddenRecords > 0
                ? String.format("%d of %d records · %d hidden (inactive plant)", visibleRecords, totalRecords, hiddenRecords)
                : String.format("%d of %d records", visibleRecords, totalRecords);

        return new InventoryRecordCountsDto(
                totalRecords,
                visibleRecords,
                hiddenRecords,
                totalDatabaseRecords,
                inactive.size(),
                displayText,
                uBatches,
                qBatches,
                bBatches
        );
    }

    /**
     * Category-level inventory summary for the Inventory by Category screen:
     * returns the 6 goods categories, the dynamic total row, and dynamic record counts.
     */
    @Transactional(readOnly = true)
    public InventoryCategorySummaryResponseDto categorySummary(Filter f) {
        if (f != null && f.bu() != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && f.plant() != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();

        List<InventoryItem> allRows = repo.findAll();
        long totalDatabaseRecords = allRows.size();
        long hiddenRecords = 0;
        List<CalcItem> activeScopeItems = new ArrayList<>();

        for (InventoryItem item : allRows) {
            String p = item.getPlant();
            boolean inUserAllowedScope = (allowed == null || allowed.contains(p));
            if (inactive.contains(p)) {
                if (inUserAllowedScope) {
                    hiddenRecords++;
                }
            } else if (visible.contains(p) || allowed == null) {
                activeScopeItems.add(calc.calc(item, t, ctx));
            }
        }

        Filter scopeOnlyFilter = (f == null) ? null : new Filter(f.bu(), f.plant(), null, null, null, null, null, null, null, null);
        long totalRecords = activeScopeItems.stream()
                .filter(x -> scopeOnlyFilter == null || scopeOnlyFilter.test(x))
                .count();

        List<CalcItem> filteredItems = activeScopeItems.stream()
                .filter(x -> f == null || f.test(x))
                .toList();
        long visibleRecords = filteredItems.size();

        String recordCountText = hiddenRecords > 0
                ? String.format("%d of %d records · %d hidden (inactive plant)", visibleRecords, totalRecords, hiddenRecords)
                : String.format("%d of %d records", visibleRecords, totalRecords);

        InventoryRecordCountsDto recordCounts = new InventoryRecordCountsDto(
                totalRecords,
                visibleRecords,
                hiddenRecords,
                totalDatabaseRecords,
                inactive.size(),
                recordCountText
        );

        // Group filtered items by category for single-pass aggregation across the 6 goods categories
        Map<String, List<CalcItem>> byCat = new LinkedHashMap<>();
        for (String cat : GOODS_CATEGORIES) {
            byCat.put(cat, new ArrayList<>());
        }
        for (CalcItem item : filteredItems) {
            if (item.matType() != null && byCat.containsKey(item.matType())) {
                byCat.get(item.matType()).add(item);
            }
        }

        List<CategorySummaryItemDto> categorySummaries = new ArrayList<>(GOODS_CATEGORIES.size());
        Set<String> overallDistinctMaterials = new HashSet<>();
        int totalBatches = 0;
        double totalU = 0.0;
        double totalQ = 0.0;
        double totalB = 0.0;
        double totalV = 0.0;
        double totalAged = 0.0;
        double totalExp = 0.0;

        for (String cat : GOODS_CATEGORIES) {
            List<CalcItem> rows = byCat.getOrDefault(cat, List.of());
            Set<String> distinctCodes = new HashSet<>();
            double u = 0.0;
            double q = 0.0;
            double b = 0.0;
            double v = 0.0;
            double aged = 0.0;
            double exp = 0.0;

            for (CalcItem x : rows) {
                if (x.code() != null && !x.code().isBlank()) {
                    distinctCodes.add(x.code());
                    overallDistinctMaterials.add(x.code());
                }
                u += x.uVal();
                q += x.qVal();
                b += x.bVal();
                v += x.value();
                if (x.age() != null && x.age() > t.agingDays()) {
                    aged += x.value();
                }
                if (x.rsl() != null && x.rsl() <= t.expiryDays()) {
                    exp += x.value();
                }
            }

            int mats = distinctCodes.size();
            int n = rows.size();
            String shortCode = SHORT.getOrDefault(cat, cat);

            categorySummaries.add(new CategorySummaryItemDto(
                    cat,
                    cat,
                    shortCode,
                    mats,
                    mats,
                    n,
                    n,
                    u,
                    u,
                    q,
                    q,
                    b,
                    b,
                    v,
                    v,
                    aged,
                    aged,
                    aged,
                    exp,
                    exp,
                    exp
            ));

            totalBatches += n;
            totalU += u;
            totalQ += q;
            totalB += b;
            totalV += v;
            totalAged += aged;
            totalExp += exp;
        }

        int totalMaterials = overallDistinctMaterials.size();
        CategorySummaryTotalsDto overallTotals = new CategorySummaryTotalsDto(
                totalMaterials,
                totalMaterials,
                totalMaterials,
                totalBatches,
                totalBatches,
                totalBatches,
                totalU,
                totalU,
                totalU,
                totalQ,
                totalQ,
                totalQ,
                totalB,
                totalB,
                totalB,
                totalV,
                totalV,
                totalV,
                totalAged,
                totalAged,
                totalAged,
                totalAged,
                totalExp,
                totalExp,
                totalExp,
                totalExp
        );

        String buScope = (f != null && !Filter.all(f.bu())) ? f.bu().trim() : "All";
        String plantScope = (f != null && !Filter.all(f.plant())) ? f.plant().trim() : "All";
        String level = !"All".equals(plantScope) ? "Plant" : (!"All".equals(buScope) ? "BU" : "Organization");
        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String syncSource = settings.get("syncSource", "SAP");
        String scopeTitle = !"All".equals(plantScope) ? plantScope : (!"All".equals(buScope) ? buScope + " BU" : orgName);

        return new InventoryCategorySummaryResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                buScope,
                plantScope,
                syncSource,
                t.agingDays(),
                t.expiryDays(),
                totalRecords,
                visibleRecords,
                hiddenRecords,
                recordCountText,
                recordCounts,
                categorySummaries,
                overallTotals
        );
    }

    /**
     * Stock Status summary for the Stock Status screen:
     * returns the 4 status cards (All Stock, Unrestricted, Quality, Blocked) with values, batch counts, and % of total value,
     * category-wise status breakdown for all 7 categories (shared by the stacked bar chart and Status-wise Quantity & Value table),
     * and dynamic record counts.
     */
    @Transactional(readOnly = true)
    public StockStatusSummaryResponseDto stockStatusSummary(Filter f) {
        if (f != null && f.bu() != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && f.plant() != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();

        List<InventoryItem> allRows = repo.findAll();
        long totalDatabaseRecords = allRows.size();
        long hiddenRecords = 0;
        List<CalcItem> activeScopeItems = new ArrayList<>();

        for (InventoryItem item : allRows) {
            String p = item.getPlant();
            boolean inUserAllowedScope = (allowed == null || allowed.contains(p));
            if (inactive.contains(p)) {
                if (inUserAllowedScope) {
                    hiddenRecords++;
                }
            } else if (visible.contains(p) || allowed == null) {
                activeScopeItems.add(calc.calc(item, t, ctx));
            }
        }

        Filter scopeOnlyFilter = (f == null) ? null : new Filter(f.bu(), f.plant(), null, null, null, null, null, null, null, null);
        long totalRecords = activeScopeItems.stream()
                .filter(x -> scopeOnlyFilter == null || scopeOnlyFilter.test(x))
                .count();

        List<CalcItem> filteredItems = activeScopeItems.stream()
                .filter(x -> f == null || f.test(x))
                .toList();
        long visibleRecords = filteredItems.size();

        // Single-pass category & status aggregation across all 7 categories (MAT_TYPES)
        Map<String, List<CalcItem>> byCat = new LinkedHashMap<>();
        for (String cat : MAT_TYPES) {
            byCat.put(cat, new ArrayList<>());
        }
        for (CalcItem item : filteredItems) {
            if (item.matType() != null && byCat.containsKey(item.matType())) {
                byCat.get(item.matType()).add(item);
            }
        }

        List<CategoryStatusBreakdownDto> categoryBreakdowns = new ArrayList<>(MAT_TYPES.size());
        Set<String> overallDistinctMaterials = new HashSet<>();
        long totalBatches = 0L;
        long totalUBatches = 0L;
        long totalQBatches = 0L;
        long totalBBatches = 0L;
        double totalUQty = 0.0;
        double totalQQty = 0.0;
        double totalBQty = 0.0;
        double totalQty = 0.0;
        double totalUVal = 0.0;
        double totalQVal = 0.0;
        double totalBVal = 0.0;
        double totalVal = 0.0;

        for (String cat : MAT_TYPES) {
            List<CalcItem> rows = byCat.getOrDefault(cat, List.of());
            Set<String> distinctCodes = new HashSet<>();
            long uN = 0L;
            long qN = 0L;
            long bN = 0L;
            double uQty = 0.0;
            double qQty = 0.0;
            double bQty = 0.0;
            double qty = 0.0;
            double uVal = 0.0;
            double qVal = 0.0;
            double bVal = 0.0;
            double val = 0.0;

            for (CalcItem x : rows) {
                if (x.code() != null && !x.code().isBlank()) {
                    distinctCodes.add(x.code());
                    overallDistinctMaterials.add(x.code());
                }
                if (x.unrestrictedQty() > 0) uN++;
                if (x.qualityQty() > 0) qN++;
                if (x.blockedQty() > 0) bN++;
                uQty += x.unrestrictedQty();
                qQty += x.qualityQty();
                bQty += x.blockedQty();
                qty += x.qty();
                uVal += x.uVal();
                qVal += x.qVal();
                bVal += x.bVal();
                val += x.value();
            }

            int mats = distinctCodes.size();
            long n = rows.size();
            String shortCode = SHORT.getOrDefault(cat, cat);

            categoryBreakdowns.add(new CategoryStatusBreakdownDto(
                    cat,
                    cat,
                    shortCode,
                    mats,
                    mats,
                    n,
                    n,
                    uN,
                    uN,
                    qN,
                    qN,
                    bN,
                    bN,
                    uQty,
                    qQty,
                    bQty,
                    qty,
                    uVal,
                    uVal,
                    qVal,
                    qVal,
                    bVal,
                    bVal,
                    val,
                    val
            ));

            totalBatches += n;
            totalUBatches += uN;
            totalQBatches += qN;
            totalBBatches += bN;
            totalUQty += uQty;
            totalQQty += qQty;
            totalBQty += bQty;
            totalQty += qty;
            totalUVal += uVal;
            totalQVal += qVal;
            totalBVal += bVal;
            totalVal += val;
        }

        double uPct = totalVal > 0 ? (totalUVal * 100.0) / totalVal : 0.0;
        double qPct = totalVal > 0 ? (totalQVal * 100.0) / totalVal : 0.0;
        double bPct = totalVal > 0 ? (totalBVal * 100.0) / totalVal : 0.0;
        double allPct = totalVal > 0 ? 100.0 : 0.0;

        StockStatusCardDto overallStockCard = new StockStatusCardDto(
                "All", "All stock", totalVal, totalVal, totalBatches, totalBatches, allPct, allPct
        );
        StockStatusCardDto unrestrictedCard = new StockStatusCardDto(
                "Unrestricted", "Unrestricted stock", totalUVal, totalUVal, totalUBatches, totalUBatches, uPct, uPct
        );
        StockStatusCardDto qualityCard = new StockStatusCardDto(
                "Quality", "Quality stock", totalQVal, totalQVal, totalQBatches, totalQBatches, qPct, qPct
        );
        StockStatusCardDto blockedCard = new StockStatusCardDto(
                "Blocked", "Blocked stock", totalBVal, totalBVal, totalBBatches, totalBBatches, bPct, bPct
        );

        int totalMaterials = overallDistinctMaterials.size();
        CategoryStatusBreakdownDto overallTotals = new CategoryStatusBreakdownDto(
                "All",
                "All",
                "ALL",
                totalMaterials,
                totalMaterials,
                totalBatches,
                totalBatches,
                totalUBatches,
                totalUBatches,
                totalQBatches,
                totalQBatches,
                totalBBatches,
                totalBBatches,
                totalUQty,
                totalQQty,
                totalBQty,
                totalQty,
                totalUVal,
                totalUVal,
                totalQVal,
                totalQVal,
                totalBVal,
                totalBVal,
                totalVal,
                totalVal
        );

        String recordCountText = hiddenRecords > 0
                ? String.format("%d of %d records · %d hidden (inactive plant)", visibleRecords, totalRecords, hiddenRecords)
                : String.format("%d of %d records", visibleRecords, totalRecords);

        InventoryRecordCountsDto recordCounts = new InventoryRecordCountsDto(
                totalRecords,
                visibleRecords,
                hiddenRecords,
                totalDatabaseRecords,
                inactive.size(),
                recordCountText,
                totalUBatches,
                totalQBatches,
                totalBBatches
        );

        String buScope = (f != null && !Filter.all(f.bu())) ? f.bu().trim() : "All";
        String plantScope = (f != null && !Filter.all(f.plant())) ? f.plant().trim() : "All";
        String level = !"All".equals(plantScope) ? "Plant" : (!"All".equals(buScope) ? "BU" : "Organization");
        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String syncSource = settings.get("syncSource", "SAP");
        String scopeTitle = !"All".equals(plantScope) ? plantScope : (!"All".equals(buScope) ? buScope + " BU" : orgName);

        return new StockStatusSummaryResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                buScope,
                plantScope,
                syncSource,
                totalDatabaseRecords,
                totalRecords,
                visibleRecords,
                hiddenRecords,
                hiddenRecords,
                recordCountText,
                recordCounts,
                totalVal,
                totalBatches,
                totalUVal,
                totalUBatches,
                uPct,
                totalQVal,
                totalQBatches,
                qPct,
                totalBVal,
                totalBBatches,
                bPct,
                overallStockCard,
                unrestrictedCard,
                qualityCard,
                blockedCard,
                List.of(overallStockCard, unrestrictedCard, qualityCard, blockedCard),
                categoryBreakdowns,
                overallTotals
        );
    }

    /**
     * Normalizes an aging bucket query parameter (e.g. "0-30" -> "0–30", "181-365" -> "181–365", ">180", ">365", "All").
     */
    public static String normalizeAgingBucket(String raw) {
        if (raw == null || raw.isBlank() || "All".equalsIgnoreCase(raw.trim())) {
            return "All";
        }
        String b = raw.trim().replace('-', '–').replace(" ", "");
        return switch (b) {
            case "0–30" -> "0–30";
            case "31–90" -> "31–90";
            case "91–180" -> "91–180";
            case "181–365" -> "181–365";
            case ">365", "365+", ">365d" -> ">365";
            case ">180", "180+", ">180d", "aged" -> ">180";
            default -> raw.trim();
        };
    }

    /**
     * Normalizes Management Lens query parameter:
     * - "All" ("All aged stock")
     * - "HV" ("High-value + aged")
     * - "BR" ("Blocked/restricted + aged")
     */
    public static String normalizeAgingLens(String raw) {
        if (raw == null || raw.isBlank() || "All".equalsIgnoreCase(raw.trim()) || "all_aged".equalsIgnoreCase(raw.trim())) {
            return "All";
        }
        String l = raw.trim().toUpperCase();
        if ("HV".equals(l) || l.contains("HIGH")) return "HV";
        if ("BR".equals(l) || l.contains("BLOCK") || l.contains("RESTRICT")) return "BR";
        return "All";
    }

    public static boolean matchesAgingBucket(CalcItem x, String normalizedBucket, int agingThresholdDays) {
        if (x.age() == null) return false;
        if (normalizedBucket == null || "All".equalsIgnoreCase(normalizedBucket)) return true;
        if (">180".equalsIgnoreCase(normalizedBucket)) return x.age() > agingThresholdDays;
        if (x.bucket() == null) return false;
        return normalizedBucket.equalsIgnoreCase(x.bucket())
                || normalizedBucket.replace('–', '-').equalsIgnoreCase(x.bucket().replace('–', '-'));
    }

    public static boolean matchesAgingLens(CalcItem x, String normalizedLens, Thresholds t) {
        if (x.age() == null) return false;
        if ("HV".equals(normalizedLens)) {
            return x.age() > t.agingDays() && x.value() >= t.highValue();
        }
        if ("BR".equals(normalizedLens)) {
            return x.age() > t.agingDays() && x.restricted();
        }
        return true;
    }

    /**
     * Enriches a CalcItem into an AgingDetailItemDto with Priority, Responsible Function, and Required Action.
     */
    private AgingDetailItemDto toAgingDetailItem(CalcItem x, Thresholds t, Map<String, ActionItem> openActionsByKey) {
        ActionItem openAct = (x.itemKey() != null && openActionsByKey != null) ? openActionsByKey.get(x.itemKey()) : null;
        String suggestedFn = ActionService.defaultFn(x);
        String[] suggested = ActionService.suggest(x);
        String respFn = (openAct != null && openAct.getFunctionName() != null && !openAct.getFunctionName().isBlank())
                ? openAct.getFunctionName()
                : suggestedFn;
        String reqAction = (openAct != null && openAct.getPlan() != null && !openAct.getPlan().isBlank())
                ? openAct.getPlan()
                : (suggested[1] != null && !suggested[1].isBlank() ? suggested[1] : suggested[0]);
        String prio = (openAct != null && openAct.getPriority() != null && !openAct.getPriority().isBlank())
                ? openAct.getPriority()
                : x.prio();
        String statusStr = (x.statuses() == null || x.statuses().isEmpty()) ? "Unrestricted" : String.join("/", x.statuses());

        return new AgingDetailItemDto(
                x.id(),
                x.itemKey(),
                x.bu(),
                x.plant(),
                x.name(),
                x.name(),
                x.code(),
                x.matType(),
                x.matType(),
                SHORT.getOrDefault(x.matType(), x.matType()),
                x.dept(),
                x.subCat(),
                x.storageLoc(),
                x.batch(),
                x.uom(),
                x.qty(),
                x.qty(),
                x.unrestrictedQty(),
                x.qualityQty(),
                x.blockedQty(),
                x.unitCost(),
                x.value(),
                x.uVal(),
                x.qVal(),
                x.bVal(),
                x.statuses(),
                statusStr,
                x.restricted(),
                x.value() >= t.highValue(),
                x.receiptDate(),
                x.lying(),
                x.lyingSince(),
                x.age(),
                x.bucket(),
                x.mfgDate(),
                x.expiryDate(),
                x.dateType(),
                x.rsl(),
                x.band(),
                x.lastIssueDate(),
                x.dsi(),
                x.movement(),
                x.consStatus(),
                x.flags(),
                x.score(),
                prio,
                prio,
                respFn,
                suggestedFn,
                suggested[0],
                reqAction,
                openAct != null ? openAct.getId() : null,
                openAct != null ? openAct.getStage() : null,
                openAct != null ? openAct.getPerson() : null,
                openAct != null ? openAct.getTargetDate() : null,
                openAct != null
        );
    }

    /**
     * Returns all filtered & sorted AgingDetailItemDto rows for the Management Detail table / CSV export.
     * By default (when bucket is not explicitly specified and lens is All), if defaultOver180 is true,
     * filters to >180 days; if bucket is specified (e.g., "0–30", "181–365", ">365", ">180", "All"), applies that bucket.
     * Sorted oldest first (age descending).
     */
    @Transactional(readOnly = true)
    public List<AgingDetailItemDto> agingDetailItems(
            Filter f,
            String lensParam,
            String bucketParam,
            boolean defaultOver180) {
        Thresholds t = settings.thresholds();
        String normLens = normalizeAgingLens(lensParam);
        String effectiveBucket;
        if (bucketParam == null || bucketParam.isBlank()) {
            effectiveBucket = defaultOver180 ? ">180" : "All";
        } else {
            effectiveBucket = normalizeAgingBucket(bucketParam);
        }

        // If no category filter was provided on the Aging page, default to Goods (excl. Consumable)
        // only when caller explicitly requests "Goods"; otherwise respect f.cat()
        List<CalcItem> base = calculated(f);

        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : actions.findAll()) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }

        return base.stream()
                .filter(x -> x.age() != null)
                .filter(x -> matchesAgingLens(x, normLens, t))
                .filter(x -> matchesAgingBucket(x, effectiveBucket, t.agingDays()))
                .sorted(Comparator.comparing((CalcItem x) -> x.age() == null ? -1 : x.age()).reversed()
                        .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed()))
                .map(x -> toAgingDetailItem(x, t, openActionsByKey))
                .toList();
    }

    /**
     * Paginated Management Detail API for the Inventory Aging screen.
     */
    @Transactional(readOnly = true)
    public AgingDetailPageDto agingDetailsPage(
            Filter f,
            String lensParam,
            String bucketParam,
            boolean defaultOver180,
            int page,
            int size) {
        int safePage = Math.max(0, page);
        int safeSize = size <= 0 ? 25 : Math.min(size, 1000);
        String normLens = normalizeAgingLens(lensParam);
        String effectiveBucket = (bucketParam == null || bucketParam.isBlank())
                ? (defaultOver180 ? ">180" : "All")
                : normalizeAgingBucket(bucketParam);
        String catScope = (f != null && !Filter.all(f.cat())) ? f.cat().trim() : "All";

        List<AgingDetailItemDto> allMatching = agingDetailItems(f, normLens, effectiveBucket, defaultOver180);
        long totalElements = allMatching.size();
        double totalValue = allMatching.stream().mapToDouble(AgingDetailItemDto::value).sum();
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / safeSize);
        int fromIdx = (int) Math.min((long) safePage * safeSize, totalElements);
        int toIdx = (int) Math.min((long) fromIdx + safeSize, totalElements);
        List<AgingDetailItemDto> pageContent = allMatching.subList(fromIdx, toIdx);

        return new AgingDetailPageDto(
                pageContent,
                pageContent,
                safePage,
                safeSize,
                totalElements,
                totalElements,
                totalPages,
                totalValue,
                effectiveBucket,
                normLens,
                catScope
        );
    }

    /**
     * Comprehensive Inventory Aging Summary API:
     * - 5 aging buckets (0–30, 31–90, 91–180, 181–365, >365) with recordCount, totalValue, and percentage
     *   (used by both Summary Cards and Ageing Profile chart)
     * - Category aggregation for inventory aged >180 days (category, batchCount, agedValue, restrictedValue, highValueItemCount)
     * - Management Lens filtering (All aged stock, High-value + aged, Blocked/restricted + aged)
     * - Dynamic record counts (total, visible, hidden/inactive-plant, managementDetailCount)
     * - First page (or requested page) of Management Detail records sorted oldest first.
     */
    @Transactional(readOnly = true)
    public InventoryAgingSummaryResponseDto agingSummary(
            Filter f,
            String lensParam,
            String bucketParam,
            boolean defaultOver180,
            int page,
            int size) {
        if (f != null && f.bu() != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && f.plant() != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();

        String normLens = normalizeAgingLens(lensParam);
        String effectiveBucket = (bucketParam == null || bucketParam.isBlank())
                ? (defaultOver180 ? ">180" : "All")
                : normalizeAgingBucket(bucketParam);

        List<InventoryItem> allRows = repo.findAll();
        long totalDatabaseRecords = allRows.size();
        long hiddenRecords = 0;
        List<CalcItem> activeScopeItems = new ArrayList<>();

        for (InventoryItem item : allRows) {
            String p = item.getPlant();
            boolean inUserAllowedScope = (allowed == null || allowed.contains(p));
            if (inactive.contains(p)) {
                if (inUserAllowedScope) {
                    hiddenRecords++;
                }
            } else if (visible.contains(p) || allowed == null) {
                activeScopeItems.add(calc.calc(item, t, ctx));
            }
        }

        Filter scopeOnlyFilter = (f == null) ? null : new Filter(f.bu(), f.plant(), null, null, null, null, null, null, null, null);
        long totalRecords = activeScopeItems.stream()
                .filter(x -> scopeOnlyFilter == null || scopeOnlyFilter.test(x))
                .count();

        List<CalcItem> filteredItems = activeScopeItems.stream()
                .filter(x -> f == null || f.test(x))
                .toList();
        long visibleRecords = filteredItems.size();

        // Items in aging scope (have non-null age and satisfy the active Management Lens)
        List<CalcItem> lensFilteredItems = filteredItems.stream()
                .filter(x -> x.age() != null)
                .filter(x -> matchesAgingLens(x, normLens, t))
                .toList();

        double totalAgingScopeValue = lensFilteredItems.stream().mapToDouble(CalcItem::value).sum();
        long totalAgingScopeCount = lensFilteredItems.size();

        // 1. 5 Aging Buckets (0–30, 31–90, 91–180, 181–365, >365)
        List<AgingBucketSummaryDto> bucketSummaries = new ArrayList<>(CalcService.BUCKETS.length);
        for (int idx = 0; idx < CalcService.BUCKETS.length; idx++) {
            String bName = CalcService.BUCKETS[idx];
            long bCount = 0L;
            double bVal = 0.0;
            for (CalcItem x : lensFilteredItems) {
                if (bName.equals(x.bucket())) {
                    bCount++;
                    bVal += x.value();
                }
            }
            double pct = totalAgingScopeValue > 0 ? (bVal * 100.0) / totalAgingScopeValue : 0.0;
            bucketSummaries.add(new AgingBucketSummaryDto(
                    bName, bName, idx, idx, bCount, bCount, bCount, bVal, bVal, bVal, bVal, pct, pct
            ));
        }

        // 2. Category Aggregation for inventory aged >180 days (respecting active filters, lens, and selected bucket if any)
        List<CalcItem> agedOver180Items = lensFilteredItems.stream()
                .filter(x -> x.age() != null && x.age() > t.agingDays())
                .filter(x -> "All".equals(effectiveBucket) || ">180".equals(effectiveBucket) || matchesAgingBucket(x, effectiveBucket, t.agingDays()))
                .toList();

        // Determine categories to include in Aged Value by Category table
        String catScope = (f != null && !Filter.all(f.cat())) ? f.cat().trim() : "All";
        List<String> categoryOrder = "Goods".equalsIgnoreCase(catScope) ? GOODS_CATEGORIES : MAT_TYPES;

        Map<String, List<CalcItem>> agedByCat = new LinkedHashMap<>();
        for (String c : categoryOrder) {
            agedByCat.put(c, new ArrayList<>());
        }
        for (CalcItem x : agedOver180Items) {
            if (x.matType() != null && agedByCat.containsKey(x.matType())) {
                agedByCat.get(x.matType()).add(x);
            }
        }

        List<AgingCategorySummaryDto> categorySummaries = new ArrayList<>(categoryOrder.size());
        long totAgedBatches = 0L;
        double totAgedVal = 0.0;
        double totRestrVal = 0.0;
        long totRestrBatches = 0L;
        long totHvCount = 0L;
        double totHvVal = 0.0;

        for (String c : categoryOrder) {
            List<CalcItem> rows = agedByCat.getOrDefault(c, List.of());
            long n = rows.size();
            double agedVal = 0.0;
            double restrVal = 0.0;
            long restrBatches = 0L;
            long hvCount = 0L;
            double hvVal = 0.0;

            for (CalcItem x : rows) {
                agedVal += x.value();
                if (x.restricted()) {
                    // Restricted value on aged batch (blocked + quality value, or full batch value if restricted)
                    restrVal += (x.qVal() + x.bVal() > 0) ? (x.qVal() + x.bVal()) : x.value();
                    restrBatches++;
                }
                if (x.value() >= t.highValue()) {
                    hvCount++;
                    hvVal += x.value();
                }
            }

            categorySummaries.add(new AgingCategorySummaryDto(
                    c,
                    c,
                    SHORT.getOrDefault(c, c),
                    n,
                    n,
                    agedVal,
                    agedVal,
                    agedVal,
                    restrVal,
                    restrVal,
                    restrBatches,
                    hvCount,
                    hvCount,
                    hvVal
            ));

            totAgedBatches += n;
            totAgedVal += agedVal;
            totRestrVal += restrVal;
            totRestrBatches += restrBatches;
            totHvCount += hvCount;
            totHvVal += hvVal;
        }

        AgingCategorySummaryDto categoryTotals = new AgingCategorySummaryDto(
                "Total",
                "Total",
                "TOT",
                totAgedBatches,
                totAgedBatches,
                totAgedVal,
                totAgedVal,
                totAgedVal,
                totRestrVal,
                totRestrVal,
                totRestrBatches,
                totHvCount,
                totHvCount,
                totHvVal
        );

        // 3. Management Detail records (filtered by lens + effectiveBucket, sorted oldest first)
        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : actions.findAll()) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }

        List<AgingDetailItemDto> allDetailItems = lensFilteredItems.stream()
                .filter(x -> matchesAgingBucket(x, effectiveBucket, t.agingDays()))
                .sorted(Comparator.comparing((CalcItem x) -> x.age() == null ? -1 : x.age()).reversed()
                        .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed()))
                .map(x -> toAgingDetailItem(x, t, openActionsByKey))
                .toList();

        long managementDetailCount = allDetailItems.size();
        double managementDetailTotalValue = allDetailItems.stream().mapToDouble(AgingDetailItemDto::value).sum();
        int safePage = Math.max(0, page);
        int safeSize = size <= 0 ? 25 : Math.min(size, 1000);
        int totalPages = managementDetailCount == 0 ? 0 : (int) Math.ceil((double) managementDetailCount / safeSize);
        int fromIdx = (int) Math.min((long) safePage * safeSize, managementDetailCount);
        int toIdx = (int) Math.min((long) fromIdx + safeSize, managementDetailCount);
        List<AgingDetailItemDto> pageItems = allDetailItems.subList(fromIdx, toIdx);

        AgingDetailPageDto detailPage = new AgingDetailPageDto(
                pageItems,
                pageItems,
                safePage,
                safeSize,
                managementDetailCount,
                managementDetailCount,
                totalPages,
                managementDetailTotalValue,
                effectiveBucket,
                normLens,
                catScope
        );

        long uBatches = filteredItems.stream().filter(x -> x.unrestrictedQty() > 0).count();
        long qBatches = filteredItems.stream().filter(x -> x.qualityQty() > 0).count();
        long bBatches = filteredItems.stream().filter(x -> x.blockedQty() > 0).count();

        String recordCountText = hiddenRecords > 0
                ? String.format("%d of %d records · %d hidden (inactive plant)", visibleRecords, totalRecords, hiddenRecords)
                : String.format("%d of %d records", visibleRecords, totalRecords);

        InventoryRecordCountsDto recordCounts = new InventoryRecordCountsDto(
                totalRecords,
                visibleRecords,
                hiddenRecords,
                totalDatabaseRecords,
                inactive.size(),
                recordCountText,
                uBatches,
                qBatches,
                bBatches
        );

        String buScope = (f != null && !Filter.all(f.bu())) ? f.bu().trim() : "All";
        String plantScope = (f != null && !Filter.all(f.plant())) ? f.plant().trim() : "All";
        String level = !"All".equals(plantScope) ? "Plant" : (!"All".equals(buScope) ? "BU" : "Organization");
        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String syncSource = settings.get("syncSource", "SAP");
        String scopeTitle = !"All".equals(plantScope) ? plantScope : (!"All".equals(buScope) ? buScope + " BU" : orgName);

        return new InventoryAgingSummaryResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                buScope,
                plantScope,
                syncSource,
                t.agingDays(),
                t.highValue(),
                catScope,
                normLens,
                effectiveBucket,
                totalDatabaseRecords,
                totalRecords,
                visibleRecords,
                hiddenRecords,
                hiddenRecords,
                managementDetailCount,
                managementDetailTotalValue,
                recordCountText,
                recordCounts,
                totalAgingScopeValue,
                totalAgingScopeCount,
                totAgedVal,
                totAgedBatches,
                totRestrVal,
                totHvCount,
                bucketSummaries,
                categorySummaries,
                categoryTotals,
                detailPage
        );
    }

    /**
     * Normalizes a Shelf-Life Band query parameter for Expiry Monitoring:
     * - "ALL" / "All" -> "All"
     * - "EXPIRED" / "Expired" -> "Expired"
     * - "0_30" / "0-30" / "0–30" / "≤30" / "<=30" -> "≤30"
     * - "31_90" / "31-90" / "31–90" -> "31–90"
     * - "91_180" / "91-180" / "91–180" -> "91–" + expiryThresholdDays
     * - "WITHOUT_ACTION" / "NO_ACTION" -> "WITHOUT_ACTION"
     */
    public static String normalizeExpiryBand(String raw, int expiryThresholdDays) {
        if (raw == null || raw.isBlank() || "All".equalsIgnoreCase(raw.trim())) {
            return "All";
        }
        String s = raw.trim();
        String u = s.toUpperCase().replace('–', '-').replace('_', '-').replace(" ", "");
        if ("ALL".equals(u) || "TOTAL".equals(u) || "LE180".equals(u) || "<=180".equals(u) || "≤180".equals(u)) {
            return "All";
        }
        if ("EXPIRED".equals(u) || "ALREADY-EXPIRED".equals(u) || "<0".equals(u)) {
            return "Expired";
        }
        if ("0-30".equals(u) || "<=30".equals(u) || "≤30".equals(u) || "LE30".equals(u) || "WITHIN30".equals(u)) {
            return "≤30";
        }
        if ("31-90".equals(u) || "WITHIN31TO90".equals(u)) {
            return "31–90";
        }
        if (u.startsWith("91-") || "WITHIN91TO180".equals(u)) {
            return "91–" + expiryThresholdDays;
        }
        if ("WITHOUT-ACTION".equals(u) || "NO-ACTION".equals(u) || "UNASSIGNED".equals(u) || "WITHOUTACTIONPLAN".equals(u)) {
            return "WITHOUT_ACTION";
        }
        return s;
    }

    public static String expiryBandCode(String normalizedBand, int expiryThresholdDays) {
        if (normalizedBand == null || "All".equalsIgnoreCase(normalizedBand)) return "ALL";
        if ("Expired".equalsIgnoreCase(normalizedBand)) return "EXPIRED";
        if ("≤30".equals(normalizedBand)) return "0_30";
        if ("31–90".equals(normalizedBand)) return "31_90";
        if (("91–" + expiryThresholdDays).equals(normalizedBand) || normalizedBand.startsWith("91")) return "91_180";
        if ("WITHOUT_ACTION".equalsIgnoreCase(normalizedBand)) return "WITHOUT_ACTION";
        return normalizedBand;
    }

    public static boolean matchesExpiryBand(
            CalcItem x,
            String normalizedBand,
            int expiryThresholdDays,
            Map<String, ActionItem> openActionsByKey) {
        if (x.rsl() == null || x.rsl() > expiryThresholdDays) return false;
        if (normalizedBand == null || "All".equalsIgnoreCase(normalizedBand)) return true;
        if ("WITHOUT_ACTION".equalsIgnoreCase(normalizedBand)) {
            return x.itemKey() == null || openActionsByKey == null || !openActionsByKey.containsKey(x.itemKey());
        }
        if (x.band() == null) return false;
        return normalizedBand.equalsIgnoreCase(x.band())
                || normalizedBand.replace('–', '-').equalsIgnoreCase(x.band().replace('–', '-'));
    }

    private ExpiryMonitoringItemDto toExpiryMonitoringItem(
            CalcItem x,
            Map<String, ActionItem> openActionsByKey) {
        ActionItem openAct = (x.itemKey() != null && openActionsByKey != null) ? openActionsByKey.get(x.itemKey()) : null;
        boolean hasActionPlan = openAct != null;
        String suggestedFn = ActionService.defaultFn(x);
        String[] suggested = ActionService.suggest(x);

        String actionPlan = openAct != null ? openAct.getPlan() : null;
        String respFn = openAct != null ? openAct.getFunctionName() : null;
        String respPerson = openAct != null ? openAct.getPerson() : null;
        String responsible = null;
        if (openAct != null) {
            if (respFn != null && !respFn.isBlank() && respPerson != null && !respPerson.isBlank()) {
                responsible = respFn + " · " + respPerson;
            } else if (respPerson != null && !respPerson.isBlank()) {
                responsible = respPerson;
            } else if (respFn != null && !respFn.isBlank()) {
                responsible = respFn;
            }
        }
        LocalDate targetCompletion = openAct != null ? openAct.getTargetDate() : null;
        String prio = (openAct != null && openAct.getPriority() != null && !openAct.getPriority().isBlank())
                ? openAct.getPriority()
                : x.prio();
        String statusStr = (x.statuses() == null || x.statuses().isEmpty()) ? "Unrestricted" : String.join("/", x.statuses());
        String monDateType = (x.dateType() != null && !x.dateType().isBlank()) ? x.dateType() : "Expiry";

        return new ExpiryMonitoringItemDto(
                x.id(),
                x.itemKey(),
                x.bu(),
                x.plant(),
                x.name(),
                x.name(),
                x.name(),
                x.code(),
                x.code(),
                x.matType(),
                x.matType(),
                SHORT.getOrDefault(x.matType(), x.matType()),
                x.dept(),
                x.subCat(),
                x.storageLoc(),
                x.batch(),
                x.uom(),
                x.qty(),
                x.qty(),
                x.unrestrictedQty(),
                x.qualityQty(),
                x.blockedQty(),
                x.unitCost(),
                x.value(),
                x.uVal(),
                x.qVal(),
                x.bVal(),
                x.statuses(),
                statusStr,
                x.restricted(),
                x.receiptDate(),
                x.lying(),
                x.lyingSince(),
                x.age(),
                x.bucket(),
                x.mfgDate(),
                x.expiryDate(),
                x.expiryDate(),
                monDateType,
                monDateType,
                x.rsl(),
                x.rsl(),
                x.band(),
                x.band(),
                x.lastIssueDate(),
                x.dsi(),
                x.movement(),
                x.consStatus(),
                x.flags(),
                x.score(),
                prio,
                prio,
                actionPlan,
                responsible,
                respFn,
                respPerson,
                targetCompletion,
                targetCompletion,
                openAct != null ? openAct.getId() : null,
                openAct != null ? openAct.getStage() : null,
                openAct != null ? openAct.getActionType() : null,
                hasActionPlan,
                suggestedFn,
                suggested[0],
                suggested[1]
        );
    }

    /**
     * Returns all filtered & sorted ExpiryMonitoringItemDto records within the expiry monitoring window (rsl <= expiryDays),
     * filtered by the active Filter and Shelf-Life Band, sorted by remainingDays (rsl) ascending (most urgent / expired first).
     */
    @Transactional(readOnly = true)
    public List<ExpiryMonitoringItemDto> expiryMonitoringItems(Filter f, String bandParam) {
        Thresholds t = settings.thresholds();
        String normBand = normalizeExpiryBand(bandParam, t.expiryDays());
        List<CalcItem> base = calculated(f);

        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : actions.findAll()) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }

        return base.stream()
                .filter(x -> x.rsl() != null && x.rsl() <= t.expiryDays())
                .filter(x -> matchesExpiryBand(x, normBand, t.expiryDays(), openActionsByKey))
                .sorted(Comparator.comparingInt((CalcItem x) -> x.rsl() == null ? Integer.MAX_VALUE : x.rsl())
                        .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed()))
                .map(x -> toExpiryMonitoringItem(x, openActionsByKey))
                .toList();
    }

    /**
     * Paginated Monitoring View API for Expiry ≤180 Days — Monitoring View.
     */
    @Transactional(readOnly = true)
    public ExpiryMonitoringPageDto expiryMonitoringPage(Filter f, String bandParam, int page, int size) {
        Thresholds t = settings.thresholds();
        int safePage = Math.max(0, page);
        int safeSize = size <= 0 ? 25 : Math.min(size, 1000);
        String normBand = normalizeExpiryBand(bandParam, t.expiryDays());
        String catScope = (f != null && !Filter.all(f.cat())) ? f.cat().trim() : "All";

        List<ExpiryMonitoringItemDto> allMatching = expiryMonitoringItems(f, normBand);
        long totalElements = allMatching.size();
        double totalValue = allMatching.stream().mapToDouble(ExpiryMonitoringItemDto::value).sum();
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / safeSize);
        int fromIdx = (int) Math.min((long) safePage * safeSize, totalElements);
        int toIdx = (int) Math.min((long) fromIdx + safeSize, totalElements);
        List<ExpiryMonitoringItemDto> pageContent = allMatching.subList(fromIdx, toIdx);

        return new ExpiryMonitoringPageDto(
                pageContent,
                pageContent,
                safePage,
                safeSize,
                totalElements,
                totalElements,
                totalPages,
                totalValue,
                totalValue,
                normBand,
                catScope
        );
    }

    /**
     * Comprehensive Expiry Monitoring Summary API:
     * - Total Expiry <= 180 Days (value & batch count)
     * - Already Expired (value & batch count)
     * - <= 30 Days Left (value & batch count)
     * - 31-90 Days Left (value & batch count)
     * - 91-180 Days Left (value & batch count)
     * - Without Action Plan (count & total value)
     * - Overall record counts (total, visible, hidden/inactive-plant)
     * - Paginated Monitoring View records (sorted by remainingDays ascending).
     */
    @Transactional(readOnly = true)
    public ExpiryMonitoringSummaryResponseDto expirySummary(Filter f, String bandParam, int page, int size) {
        if (f != null && f.bu() != null && !Filter.all(f.bu())) {
            current.requireBuScope(f.bu());
        }
        if (f != null && f.plant() != null && !Filter.all(f.plant())) {
            current.requireScope(f.plant());
        }
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();

        String normBand = normalizeExpiryBand(bandParam, t.expiryDays());
        String catScope = (f != null && !Filter.all(f.cat())) ? f.cat().trim() : "All";

        List<InventoryItem> allRows = repo.findAll();
        long totalDatabaseRecords = allRows.size();
        long hiddenRecords = 0;
        List<CalcItem> activeScopeItems = new ArrayList<>();

        for (InventoryItem item : allRows) {
            String p = item.getPlant();
            boolean inUserAllowedScope = (allowed == null || allowed.contains(p));
            if (inactive.contains(p)) {
                if (inUserAllowedScope) {
                    hiddenRecords++;
                }
            } else if (visible.contains(p) || allowed == null) {
                activeScopeItems.add(calc.calc(item, t, ctx));
            }
        }

        Filter scopeOnlyFilter = (f == null) ? null : new Filter(f.bu(), f.plant(), null, null, null, null, null, null, null, null);
        long totalRecords = activeScopeItems.stream()
                .filter(x -> scopeOnlyFilter == null || scopeOnlyFilter.test(x))
                .count();

        List<CalcItem> filteredItems = activeScopeItems.stream()
                .filter(x -> f == null || f.test(x))
                .toList();
        long visibleRecords = filteredItems.size();

        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : actions.findAll()) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }

        // All items in the expiry monitoring window (remainingDays <= expiryThresholdDays, including already expired < 0)
        List<CalcItem> windowItems = filteredItems.stream()
                .filter(x -> x.rsl() != null && x.rsl() <= t.expiryDays())
                .toList();

        long totalExpCount = windowItems.size();
        double totalExpVal = 0.0;

        long expiredCount = 0L;
        double expiredVal = 0.0;

        long le30Count = 0L;
        double le30Val = 0.0;

        long d31To90Count = 0L;
        double d31To90Val = 0.0;

        long d91To180Count = 0L;
        double d91To180Val = 0.0;

        long noActionCount = 0L;
        double noActionVal = 0.0;

        String band91Name = "91–" + t.expiryDays();

        for (CalcItem x : windowItems) {
            double v = x.value();
            totalExpVal += v;
            String b = x.band();
            if ("Expired".equals(b)) {
                expiredCount++;
                expiredVal += v;
            } else if ("≤30".equals(b)) {
                le30Count++;
                le30Val += v;
            } else if ("31–90".equals(b)) {
                d31To90Count++;
                d31To90Val += v;
            } else if (band91Name.equals(b)) {
                d91To180Count++;
                d91To180Val += v;
            }
            if (x.itemKey() == null || !openActionsByKey.containsKey(x.itemKey())) {
                noActionCount++;
                noActionVal += v;
            }
        }

        double totPct = totalExpVal > 0 ? 100.0 : 0.0;
        double expdPct = totalExpVal > 0 ? (expiredVal * 100.0) / totalExpVal : 0.0;
        double le30Pct = totalExpVal > 0 ? (le30Val * 100.0) / totalExpVal : 0.0;
        double d31Pct = totalExpVal > 0 ? (d31To90Val * 100.0) / totalExpVal : 0.0;
        double d91Pct = totalExpVal > 0 ? (d91To180Val * 100.0) / totalExpVal : 0.0;
        double noActPct = totalExpVal > 0 ? (noActionVal * 100.0) / totalExpVal : 0.0;

        ExpiryBandSummaryDto totalExpiry180 = new ExpiryBandSummaryDto(
                "All", "All", "ALL", "Total expiry ≤" + t.expiryDays() + " days",
                -1, -1, totalExpCount, totalExpCount, totalExpCount, totalExpVal, totalExpVal, totalExpVal, totPct, totPct
        );
        ExpiryBandSummaryDto alreadyExpired = new ExpiryBandSummaryDto(
                "Expired", "Expired", "EXPIRED", "Already expired",
                0, 0, expiredCount, expiredCount, expiredCount, expiredVal, expiredVal, expiredVal, expdPct, expdPct
        );
        ExpiryBandSummaryDto within30Days = new ExpiryBandSummaryDto(
                "≤30", "≤30", "0_30", "≤30 days left",
                1, 1, le30Count, le30Count, le30Count, le30Val, le30Val, le30Val, le30Pct, le30Pct
        );
        ExpiryBandSummaryDto within31To90Days = new ExpiryBandSummaryDto(
                "31–90", "31–90", "31_90", "31–90 days left",
                2, 2, d31To90Count, d31To90Count, d31To90Count, d31To90Val, d31To90Val, d31To90Val, d31Pct, d31Pct
        );
        ExpiryBandSummaryDto within91To180Days = new ExpiryBandSummaryDto(
                band91Name, band91Name, "91_180", band91Name + " days left",
                3, 3, d91To180Count, d91To180Count, d91To180Count, d91To180Val, d91To180Val, d91To180Val, d91Pct, d91Pct
        );

        // Apply active shelf-life band filter to compute monitoring view items & "Without action plan" in current band scope
        List<ExpiryMonitoringItemDto> matchingMonitoringItems = windowItems.stream()
                .filter(x -> matchesExpiryBand(x, normBand, t.expiryDays(), openActionsByKey))
                .sorted(Comparator.comparingInt((CalcItem x) -> x.rsl() == null ? Integer.MAX_VALUE : x.rsl())
                        .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed()))
                .map(x -> toExpiryMonitoringItem(x, openActionsByKey))
                .toList();

        long scopedNoActionCount = matchingMonitoringItems.stream().filter(x -> !x.hasActionPlan()).count();
        double scopedNoActionVal = matchingMonitoringItems.stream().filter(x -> !x.hasActionPlan()).mapToDouble(ExpiryMonitoringItemDto::value).sum();
        double scopedNoActPct = totalExpVal > 0 ? (scopedNoActionVal * 100.0) / totalExpVal : noActPct;

        ExpiryBandSummaryDto withoutActionPlan = new ExpiryBandSummaryDto(
                "WITHOUT_ACTION", "WITHOUT_ACTION", "WITHOUT_ACTION", "Without action plan",
                4, 4, scopedNoActionCount, scopedNoActionCount, scopedNoActionCount,
                scopedNoActionVal, scopedNoActionVal, scopedNoActionVal, scopedNoActPct, scopedNoActPct
        );

        long monitoringBatchCount = matchingMonitoringItems.size();
        double monitoringTotalValue = matchingMonitoringItems.stream().mapToDouble(ExpiryMonitoringItemDto::value).sum();

        int safePage = Math.max(0, page);
        int safeSize = size <= 0 ? 25 : Math.min(size, 1000);
        int totalPages = monitoringBatchCount == 0 ? 0 : (int) Math.ceil((double) monitoringBatchCount / safeSize);
        int fromIdx = (int) Math.min((long) safePage * safeSize, monitoringBatchCount);
        int toIdx = (int) Math.min((long) fromIdx + safeSize, monitoringBatchCount);
        List<ExpiryMonitoringItemDto> pageContent = matchingMonitoringItems.subList(fromIdx, toIdx);

        ExpiryMonitoringPageDto monitoringPage = new ExpiryMonitoringPageDto(
                pageContent,
                pageContent,
                safePage,
                safeSize,
                monitoringBatchCount,
                monitoringBatchCount,
                totalPages,
                monitoringTotalValue,
                monitoringTotalValue,
                normBand,
                catScope
        );

        long uBatches = filteredItems.stream().filter(x -> x.unrestrictedQty() > 0).count();
        long qBatches = filteredItems.stream().filter(x -> x.qualityQty() > 0).count();
        long bBatches = filteredItems.stream().filter(x -> x.blockedQty() > 0).count();

        String recordCountText = hiddenRecords > 0
                ? String.format("%d of %d records · %d hidden (inactive plant)", visibleRecords, totalRecords, hiddenRecords)
                : String.format("%d of %d records", visibleRecords, totalRecords);

        InventoryRecordCountsDto recordCounts = new InventoryRecordCountsDto(
                totalRecords,
                visibleRecords,
                hiddenRecords,
                totalDatabaseRecords,
                inactive.size(),
                recordCountText,
                uBatches,
                qBatches,
                bBatches
        );

        String buScope = (f != null && !Filter.all(f.bu())) ? f.bu().trim() : "All";
        String plantScope = (f != null && !Filter.all(f.plant())) ? f.plant().trim() : "All";
        String level = !"All".equals(plantScope) ? "Plant" : (!"All".equals(buScope) ? "BU" : "Organization");
        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String syncSource = settings.get("syncSource", "SAP");
        String scopeTitle = !"All".equals(plantScope) ? plantScope : (!"All".equals(buScope) ? buScope + " BU" : orgName);

        return new ExpiryMonitoringSummaryResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                buScope,
                plantScope,
                syncSource,
                t.expiryDays(),
                normBand,
                catScope,
                totalDatabaseRecords,
                totalRecords,
                visibleRecords,
                hiddenRecords,
                hiddenRecords,
                recordCountText,
                recordCounts,
                monitoringBatchCount,
                monitoringTotalValue,
                totalExpiry180,
                alreadyExpired,
                within30Days,
                within31To90Days,
                within91To180Days,
                withoutActionPlan,
                List.of(alreadyExpired, within30Days, within31To90Days, within91To180Days),
                monitoringPage
        );
    }

    // ---------- Consumables Module Aggregation, ABC Classification, KPIs & Paginated Items ----------

    public static final Map<String, String> DEPT_SCOPE = Map.of(
            "Production", "Consumables used for production operations",
            "Engineering", "Mechanical, electrical, instrumentation, utility & maintenance consumables",
            "QC", "Consumables used for QC / laboratory activities",
            "EHS", "Consumables used for Environment, Health & Safety activities",
            "Other", "Consumables not falling under the above four departments"
    );

    public static String normalizeConsumableStatus(String raw) {
        if (raw == null || raw.isBlank() || "All".equalsIgnoreCase(raw.trim())) {
            return "All";
        }
        String s = raw.trim();
        String u = s.toUpperCase().replace('_', '-').replace(" ", "-");
        return switch (u) {
            case "NORMAL" -> "Normal";
            case "AGING" -> "Aging";
            case "LONG-LYING", "LONGLYING" -> "Long Lying";
            case "NON-MOVING", "NONMOVING" -> "Non-Moving";
            case "IDLE" -> "Idle";
            case "LL365", "LL" -> "LL365";
            case "A90", ">90" -> "A90";
            case "A180", ">180" -> "A180";
            default -> s;
        };
    }

    public static boolean matchesConsumableStatus(CalcItem x, String normalizedStatus, Thresholds t) {
        if (normalizedStatus == null || "All".equalsIgnoreCase(normalizedStatus)) return true;
        return switch (normalizedStatus) {
            case "Normal" -> "Normal".equalsIgnoreCase(x.consStatus());
            case "Aging" -> "Aging".equalsIgnoreCase(x.consStatus());
            case "Long Lying" -> "Long Lying".equalsIgnoreCase(x.consStatus());
            case "Non-Moving" -> "Non-Moving".equalsIgnoreCase(x.consStatus());
            case "Idle" -> "Long Lying".equalsIgnoreCase(x.consStatus()) || "Non-Moving".equalsIgnoreCase(x.consStatus());
            case "LL365" -> x.age() != null && x.age() > t.longLyingDays();
            case "A90" -> x.age() != null && x.age() > 90;
            case "A180" -> x.age() != null && x.age() > 180;
            default -> normalizedStatus.equalsIgnoreCase(x.consStatus());
        };
    }

    public static boolean matchesConsumableValueBand(CalcItem x, String vb, Thresholds t) {
        if (vb == null || vb.isBlank() || "All".equalsIgnoreCase(vb.trim())) return true;
        String u = vb.trim().toUpperCase();
        return switch (u) {
            case "HV", "HIGH", "HIGH_VALUE" -> x.value() >= t.highValue();
            case "L1", ">=1L" -> x.value() >= 100_000.0;
            case "K25", "25K_1L" -> x.value() >= 25_000.0 && x.value() < 100_000.0;
            case "LOW", "<25K" -> x.value() < 25_000.0;
            default -> true;
        };
    }

    /**
     * Converts the Consumables minimum value parameter.
     * The Consumables screen input is in ₹ thousand (e.g. 50 -> ₹50,000).
     */
    public static double resolveConsumableMinValueRupees(Double minValueThousand, Double rawMinValue) {
        if (minValueThousand != null && minValueThousand > 0) {
            return minValueThousand * 1000.0;
        }
        if (rawMinValue != null && rawMinValue > 0) {
            // If caller passed a small number (< 1000) via minValue on the consumables endpoint, treat as ₹ thousand;
            // if already converted (>= 1000), use as-is.
            return rawMinValue < 1000.0 ? rawMinValue * 1000.0 : rawMinValue;
        }
        return 0.0;
    }

    /**
     * Computes Pareto ABC classification ('A' = top 70% cumulative value, 'B' = next 20% [70%–90%], 'C' = last 10%)
     * for the given consumable base items.
     */
    public static Map<Long, String> computeAbcClassification(List<CalcItem> baseItems) {
        double totalVal = baseItems.stream().mapToDouble(CalcItem::value).sum();
        Map<Long, String> abcMap = new HashMap<>(baseItems.size() * 2);
        List<CalcItem> sortedByVal = new ArrayList<>(baseItems);
        sortedByVal.sort(Comparator.comparingDouble(CalcItem::value).reversed());
        double running = 0.0;
        for (CalcItem x : sortedByVal) {
            double before = running;
            running += x.value();
            String cls;
            if (totalVal <= 0) {
                cls = "C";
            } else if (before / totalVal < 0.70) {
                cls = "A";
            } else if (before / totalVal < 0.90) {
                cls = "B";
            } else {
                cls = "C";
            }
            if (x.id() != null) {
                abcMap.put(x.id(), cls);
            }
        }
        return abcMap;
    }

    public static Comparator<CalcItem> consumableComparator(String sortParam) {
        String s = (sortParam == null || sortParam.isBlank()) ? "age" : sortParam.trim().toLowerCase();
        return switch (s) {
            case "age_asc", "age_newest", "newest" ->
                    Comparator.comparingInt((CalcItem x) -> x.age() == null ? Integer.MAX_VALUE : x.age())
                            .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed());
            case "value", "value_desc", "stock_value_desc", "high_to_low" ->
                    Comparator.comparingDouble(CalcItem::value).reversed()
                            .thenComparing(Comparator.comparingInt((CalcItem x) -> x.age() == null ? -1 : x.age()).reversed());
            case "value_asc", "stock_value_asc", "low_to_high" ->
                    Comparator.comparingDouble(CalcItem::value)
                            .thenComparing(Comparator.comparingInt((CalcItem x) -> x.age() == null ? -1 : x.age()).reversed());
            case "unit", "unit_desc", "unit_cost_desc" ->
                    Comparator.comparingDouble(CalcItem::unitCost).reversed();
            case "unit_asc", "unit_cost_asc" ->
                    Comparator.comparingDouble(CalcItem::unitCost);
            case "idle", "dsi", "dsi_desc", "days_since_issue_desc" ->
                    Comparator.comparingInt((CalcItem x) -> x.dsi() != null ? x.dsi() : (x.idle() != null ? x.idle() : -1)).reversed()
                            .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed());
            case "dsi_asc", "idle_asc", "days_since_issue_asc" ->
                    Comparator.comparingInt((CalcItem x) -> x.dsi() != null ? x.dsi() : (x.idle() != null ? x.idle() : Integer.MAX_VALUE))
                            .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed());
            default -> // "age", "age_desc", "age_oldest", "oldest"
                    Comparator.comparingInt((CalcItem x) -> x.age() == null ? -1 : x.age()).reversed()
                            .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed());
        };
    }

    private ConsumableItemDto toConsumableItemDto(
            CalcItem x,
            String abcClass,
            Map<String, ActionItem> openActionsByKey) {
        ActionItem openAct = (x.itemKey() != null && openActionsByKey != null) ? openActionsByKey.get(x.itemKey()) : null;
        boolean hasOpenAction = openAct != null;
        String actionPlan = openAct != null ? (openAct.getPlan() != null && !openAct.getPlan().isBlank() ? openAct.getPlan() : openAct.getActionType()) : null;
        String respFn = openAct != null ? openAct.getFunctionName() : null;
        String respPerson = openAct != null ? openAct.getPerson() : null;
        String responsible = null;
        if (openAct != null) {
            if (respFn != null && !respFn.isBlank() && respPerson != null && !respPerson.isBlank()) {
                responsible = respFn + " · " + respPerson;
            } else if (respPerson != null && !respPerson.isBlank()) {
                responsible = respPerson;
            } else if (respFn != null && !respFn.isBlank()) {
                responsible = respFn;
            }
        }
        String actionDisplay = actionPlan != null ? actionPlan : (x.remarks() != null && !x.remarks().isBlank() ? x.remarks() : null);
        String statusStr = (x.statuses() == null || x.statuses().isEmpty()) ? "Unrestricted" : String.join("/", x.statuses());
        String dept = (x.dept() == null || x.dept().isBlank()) ? "Other" : x.dept();
        String cls = (abcClass == null || abcClass.isBlank()) ? "C" : abcClass;

        return new ConsumableItemDto(
                x.id(),
                x.itemKey(),
                x.bu(),
                x.plant(),
                x.name(),
                x.name(),
                x.name(),
                x.code(),
                x.code(),
                x.matType(),
                x.matType(),
                dept,
                dept,
                x.subCat(),
                x.subCat(),
                x.storageLoc(),
                x.batch(),
                x.uom(),
                x.qty(),
                x.qty(),
                x.unrestrictedQty(),
                x.qualityQty(),
                x.blockedQty(),
                x.unitCost(),
                x.value(),
                x.value(),
                x.uVal(),
                x.qVal(),
                x.bVal(),
                x.statuses(),
                statusStr,
                cls,
                x.receiptDate(),
                x.receiptDate(),
                x.lying(),
                x.lying(),
                x.age(),
                x.age(),
                x.bucket(),
                x.lastIssueDate(),
                x.dsi(),
                x.dsi(),
                x.idle(),
                x.movement(),
                x.consStatus(),
                x.consStatus(),
                x.flags(),
                x.score(),
                x.prio(),
                actionDisplay,
                actionPlan,
                responsible,
                respFn,
                respPerson,
                openAct != null ? openAct.getTargetDate() : null,
                openAct != null ? openAct.getId() : null,
                openAct != null ? openAct.getStage() : null,
                hasOpenAction,
                x.remarks()
        );
    }

    /**
     * Returns all filtered & sorted ConsumableItemDto records (for CSV/Excel export or pagination).
     */
    @Transactional(readOnly = true)
    public List<ConsumableItemDto> consumableItems(
            Filter topFilter,
            String itemDept,
            String consStatusParam,
            String valueBandParam,
            Double minValueThousandParam,
            String abcClassParam,
            String showTopParam,
            String sortByParam) {
        ConsumablesSummaryResponseDto summary = consumablesSummary(
                topFilter, itemDept, consStatusParam, valueBandParam, minValueThousandParam,
                abcClassParam, showTopParam, sortByParam, 0, Integer.MAX_VALUE
        );
        return summary.itemPage().content();
    }

    /**
     * Paginated Item-Level Consumable Inventory API.
     */
    @Transactional(readOnly = true)
    public ConsumablePageDto consumablesPage(
            Filter topFilter,
            String itemDept,
            String consStatusParam,
            String valueBandParam,
            Double minValueThousandParam,
            String abcClassParam,
            String showTopParam,
            String sortByParam,
            int page,
            int size) {
        return consumablesSummary(
                topFilter, itemDept, consStatusParam, valueBandParam, minValueThousandParam,
                abcClassParam, showTopParam, sortByParam, page, size
        ).itemPage();
    }

    /**
     * Comprehensive Consumables Summary, Department Summary, KPIs & Paginated Items API.
     */
    @Transactional(readOnly = true)
    public ConsumablesSummaryResponseDto consumablesSummary(
            Filter topFilter,
            String itemDept,
            String consStatusParam,
            String valueBandParam,
            Double minValueThousandParam,
            String abcClassParam,
            String showTopParam,
            String sortByParam,
            int page,
            int size) {
        if (topFilter != null && topFilter.bu() != null && !Filter.all(topFilter.bu())) {
            current.requireBuScope(topFilter.bu());
        }
        if (topFilter != null && topFilter.plant() != null && !Filter.all(topFilter.plant())) {
            current.requireScope(topFilter.plant());
        }
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();

        List<InventoryItem> allRows = repo.findAll();
        long totalDatabaseRecords = allRows.size();
        long hiddenRecords = 0;
        List<CalcItem> activeScopeItems = new ArrayList<>();

        for (InventoryItem item : allRows) {
            String p = item.getPlant();
            boolean inUserAllowedScope = (allowed == null || allowed.contains(p));
            if (inactive.contains(p)) {
                if (inUserAllowedScope) {
                    hiddenRecords++;
                }
            } else if (visible.contains(p) || allowed == null) {
                activeScopeItems.add(calc.calc(item, t, ctx));
            }
        }

        Filter scopeOnlyFilter = (topFilter == null) ? null : new Filter(topFilter.bu(), topFilter.plant(), null, null, null, null, null, null, null, null);
        long totalRecords = activeScopeItems.stream()
                .filter(x -> scopeOnlyFilter == null || scopeOnlyFilter.test(x))
                .count();

        // Top filter bar match (BU, Plant, Category, Stock Status, Department, Storage Loc, Search, Date range)
        // Note: minValue on Consumables is handled separately in ₹ thousand so we pass null minValue to topBarFilter
        Filter topBarFilter = (topFilter == null)
                ? null
                : new Filter(topFilter.bu(), topFilter.plant(), topFilter.cat(), topFilter.status(), topFilter.dept(),
                        topFilter.loc(), topFilter.q(), null, topFilter.from(), topFilter.to());

        List<CalcItem> filteredAll = activeScopeItems.stream()
                .filter(x -> topBarFilter == null || topBarFilter.test(x))
                .toList();
        long visibleRecords = filteredAll.size();

        // All Consumables matching the top filter bar
        List<CalcItem> consAll = filteredAll.stream()
                .filter(x -> "Consumable".equalsIgnoreCase(x.matType()))
                .toList();

        // 1. Department Summary & Department KPI Cards (for Production, Engineering, QC, EHS, Other)
        List<ConsumableDepartmentSummaryDto> deptSummaries = new ArrayList<>(DEPTS.size());
        long allConsCount = consAll.size();
        double allConsQty = 0.0;
        double allConsVal = 0.0;
        long allIdleCount = 0L;
        long allA90N = 0L;
        double allA90V = 0.0;
        long allA180N = 0L;
        double allA180V = 0.0;
        long allLlN = 0L;
        double allLlV = 0.0;
        long allNmN = 0L;
        double allNmV = 0.0;

        for (String dp : DEPTS) {
            List<CalcItem> r = consAll.stream()
                    .filter(x -> dp.equalsIgnoreCase(x.dept() == null || x.dept().isBlank() ? "Other" : x.dept()))
                    .toList();
            long n = r.size();
            double q = 0.0;
            double v = 0.0;
            long a90N = 0L;
            double a90V = 0.0;
            long a180N = 0L;
            double a180V = 0.0;
            long llN = 0L;
            double llV = 0.0;
            long nmN = 0L;
            double nmV = 0.0;
            long idleN = 0L;

            for (CalcItem x : r) {
                double val = x.value();
                q += x.qty();
                v += val;
                int age = x.age() != null ? x.age() : 0;
                if (age > 90) {
                    a90N++;
                    a90V += val;
                }
                if (age > 180) {
                    a180N++;
                    a180V += val;
                }
                boolean isLl = age > t.longLyingDays();
                if (isLl) {
                    llN++;
                    llV += val;
                }
                boolean isNm = "Non-Moving".equalsIgnoreCase(x.consStatus());
                if (isNm) {
                    nmN++;
                    nmV += val;
                }
                // Matches frontend deptSummary idle count & card badge
                if ("Long Lying".equalsIgnoreCase(x.consStatus()) || isNm || isLl) {
                    idleN++;
                }
            }

            // Note: in frontend inventory.component.ts line 426, idle = ll.length + nm.length;
            // and in deptCards line 543, idle = r.filter(x => x.consStatus === 'Long Lying' || x.consStatus === 'Non-Moving').length.
            // Using (Long Lying or Non-Moving) ensures each item is counted at most once, while llN + nmN is also consistent when statuses are mutually exclusive in CalcService.
            long cardIdle = llN + nmN;

            String label = "QC".equalsIgnoreCase(dp) ? "Quality Control (QC)" : dp;
            String scopeDesc = DEPT_SCOPE.getOrDefault(dp, "");

            deptSummaries.add(new ConsumableDepartmentSummaryDto(
                    dp, dp, label, scopeDesc,
                    n, n, q, q, v, v,
                    cardIdle, cardIdle,
                    a90N, a90N, a90V, a90V,
                    a180N, a180N, a180V, a180V,
                    llN, llN, llV, llV,
                    nmN, nmN, nmV
            ));

            allConsQty += q;
            allConsVal += v;
            allIdleCount += cardIdle;
            allA90N += a90N;
            allA90V += a90V;
            allA180N += a180N;
            allA180V += a180V;
            allLlN += llN;
            allLlV += llV;
            allNmN += nmN;
            allNmV += nmV;
        }

        ConsumableDepartmentSummaryDto allDepartmentsCard = new ConsumableDepartmentSummaryDto(
                "All", "All", "All departments", "All consumable departments",
                allConsCount, allConsCount, allConsQty, allConsQty, allConsVal, allConsVal,
                allIdleCount, allIdleCount,
                allA90N, allA90N, allA90V, allA90V,
                allA180N, allA180N, allA180V, allA180V,
                allLlN, allLlN, allLlV, allLlV,
                allNmN, allNmN, allNmV
        );

        // 2. Item-Level Base Scope (consBase: filtered by selected Department and Consumable Status)
        String effectiveDept = (itemDept != null && !itemDept.isBlank() && !"All".equalsIgnoreCase(itemDept.trim()))
                ? itemDept.trim()
                : ((topFilter != null && !Filter.all(topFilter.dept())) ? topFilter.dept().trim() : "All");
        String normConsStatus = normalizeConsumableStatus(consStatusParam);

        List<CalcItem> consBase = consAll.stream()
                .filter(x -> "All".equalsIgnoreCase(effectiveDept)
                        || effectiveDept.equalsIgnoreCase(x.dept() == null || x.dept().isBlank() ? "Other" : x.dept()))
                .filter(x -> matchesConsumableStatus(x, normConsStatus, t))
                .toList();

        // 3. ABC Pareto Classification on consBase
        Map<Long, String> abcMap = computeAbcClassification(consBase);

        // Value band counts & ABC counts on consBase
        Map<String, Long> vbCounts = new LinkedHashMap<>();
        vbCounts.put("All", (long) consBase.size());
        vbCounts.put("HV", consBase.stream().filter(x -> matchesConsumableValueBand(x, "HV", t)).count());
        vbCounts.put("L1", consBase.stream().filter(x -> matchesConsumableValueBand(x, "L1", t)).count());
        vbCounts.put("K25", consBase.stream().filter(x -> matchesConsumableValueBand(x, "K25", t)).count());
        vbCounts.put("LOW", consBase.stream().filter(x -> matchesConsumableValueBand(x, "LOW", t)).count());

        long countA = consBase.stream().filter(x -> "A".equals(abcMap.get(x.id()))).count();
        long countB = consBase.stream().filter(x -> "B".equals(abcMap.get(x.id()))).count();
        long countC = consBase.stream().filter(x -> "C".equals(abcMap.get(x.id()))).count();
        Map<String, Long> abcCounts = new LinkedHashMap<>();
        abcCounts.put("A", countA);
        abcCounts.put("B", countB);
        abcCounts.put("C", countC);

        // 4. Apply Value Band (vb), Minimum Value (minv in ₹ thousand -> ₹), ABC Class (abc), and Sort By (sort)
        String effectiveVb = (valueBandParam == null || valueBandParam.isBlank()) ? "All" : valueBandParam.trim();
        double minValRupees = resolveConsumableMinValueRupees(minValueThousandParam, topFilter != null ? topFilter.minValue() : null);
        String effectiveAbc = (abcClassParam == null || abcClassParam.isBlank()) ? "All" : abcClassParam.trim().toUpperCase();
        String effectiveSort = (sortByParam == null || sortByParam.isBlank()) ? "age" : sortByParam.trim();

        List<CalcItem> preTopList = consBase.stream()
                .filter(x -> matchesConsumableValueBand(x, effectiveVb, t))
                .filter(x -> minValRupees <= 0 || x.value() >= minValRupees)
                .filter(x -> "ALL".equalsIgnoreCase(effectiveAbc) || effectiveAbc.equalsIgnoreCase(abcMap.getOrDefault(x.id(), "C")))
                .sorted(consumableComparator(effectiveSort))
                .toList();

        // 5. Apply "Show" (top = All, 10, 25, 50)
        String effectiveShow = (showTopParam == null || showTopParam.isBlank()) ? "All" : showTopParam.trim();
        int topLimit = 0;
        if (!"All".equalsIgnoreCase(effectiveShow)) {
            try {
                topLimit = Integer.parseInt(effectiveShow);
            } catch (NumberFormatException ignored) {
                topLimit = 0;
            }
        }
        List<CalcItem> postTopList = (topLimit > 0 && topLimit < preTopList.size())
                ? preTopList.subList(0, topLimit)
                : preTopList;

        // 6. Compute KPI Summary (Showing, High-Value Items, Class A Pareto, Idle High-Cost)
        double baseVal = consBase.stream().mapToDouble(CalcItem::value).sum();
        double shownVal = postTopList.stream().mapToDouble(CalcItem::value).sum();
        double shownPctExact = baseVal > 0 ? (shownVal * 100.0) / baseVal : 0.0;
        long shownPctRound = Math.round(shownPctExact);

        List<CalcItem> hvItems = consBase.stream().filter(x -> x.value() >= t.highValue()).toList();
        double hvVal = hvItems.stream().mapToDouble(CalcItem::value).sum();
        double hvPctExact = baseVal > 0 ? (hvVal * 100.0) / baseVal : 0.0;
        long hvPctRound = Math.round(hvPctExact);

        List<CalcItem> aItems = consBase.stream().filter(x -> "A".equals(abcMap.get(x.id()))).toList();
        double aVal = aItems.stream().mapToDouble(CalcItem::value).sum();
        double aPctExact = baseVal > 0 ? (aVal * 100.0) / baseVal : 0.0;
        long aPctRound = Math.round(aPctExact);

        List<CalcItem> idleAItems = aItems.stream()
                .filter(x -> "Non-Moving".equalsIgnoreCase(x.consStatus()) || "Long Lying".equalsIgnoreCase(x.consStatus()))
                .toList();
        double idleAVal = idleAItems.stream().mapToDouble(CalcItem::value).sum();

        ConsumableKpiSummaryDto kpiSummary = new ConsumableKpiSummaryDto(
                postTopList.size(),
                postTopList.size(),
                preTopList.size(),
                preTopList.size(),
                consBase.size(),
                consBase.size(),
                shownVal,
                shownVal,
                baseVal,
                shownPctExact,
                shownPctRound,
                hvItems.size(),
                hvItems.size(),
                hvVal,
                hvVal,
                hvPctExact,
                hvPctRound,
                countA,
                countA,
                countB,
                countB,
                countC,
                countC,
                aVal,
                aPctExact,
                aPctRound,
                idleAItems.size(),
                idleAItems.size(),
                idleAVal,
                idleAVal,
                vbCounts,
                abcCounts
        );

        // 7. Enrich with open ActionItem data and Paginate
        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : actions.findAll()) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }

        List<ConsumableItemDto> allEnrichedItems = postTopList.stream()
                .map(x -> toConsumableItemDto(x, abcMap.getOrDefault(x.id(), "C"), openActionsByKey))
                .toList();

        long totalElements = allEnrichedItems.size();
        int safePage = Math.max(0, page);
        int safeSize = size <= 0 ? 25 : size;
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / safeSize);
        int fromIdx = (int) Math.min((long) safePage * safeSize, totalElements);
        int toIdx = (int) Math.min((long) fromIdx + safeSize, totalElements);
        List<ConsumableItemDto> pageContent = allEnrichedItems.subList(fromIdx, toIdx);

        ConsumablePageDto itemPage = new ConsumablePageDto(
                pageContent,
                pageContent,
                safePage,
                safePage,
                safeSize,
                safeSize,
                totalElements,
                totalPages,
                shownVal,
                effectiveDept,
                normConsStatus,
                effectiveVb,
                effectiveAbc,
                effectiveShow,
                effectiveSort,
                kpiSummary
        );

        long uBatches = filteredAll.stream().filter(x -> x.unrestrictedQty() > 0).count();
        long qBatches = filteredAll.stream().filter(x -> x.qualityQty() > 0).count();
        long bBatches = filteredAll.stream().filter(x -> x.blockedQty() > 0).count();

        String recordCountText = hiddenRecords > 0
                ? String.format("%d of %d records · %d hidden (inactive plant)", visibleRecords, totalRecords, hiddenRecords)
                : String.format("%d of %d records", visibleRecords, totalRecords);

        InventoryRecordCountsDto recordCounts = new InventoryRecordCountsDto(
                totalRecords,
                visibleRecords,
                hiddenRecords,
                totalDatabaseRecords,
                inactive.size(),
                recordCountText,
                uBatches,
                qBatches,
                bBatches
        );

        String buScope = (topFilter != null && !Filter.all(topFilter.bu())) ? topFilter.bu().trim() : "All";
        String plantScope = (topFilter != null && !Filter.all(topFilter.plant())) ? topFilter.plant().trim() : "All";
        String level = !"All".equals(plantScope) ? "Plant" : (!"All".equals(buScope) ? "BU" : "Organization");
        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String syncSource = settings.get("syncSource", "SAP");
        String scopeTitle = !"All".equals(plantScope) ? plantScope : (!"All".equals(buScope) ? buScope + " BU" : orgName);

        return new ConsumablesSummaryResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                buScope,
                plantScope,
                syncSource,
                t.consAgingDays(),
                t.longLyingDays(),
                t.nonMovingDays(),
                t.highValue(),
                totalDatabaseRecords,
                totalRecords,
                visibleRecords,
                hiddenRecords,
                hiddenRecords,
                recordCountText,
                recordCounts,
                allConsCount,
                allConsVal,
                allDepartmentsCard,
                deptSummaries,
                kpiSummary,
                itemPage
        );
    }

    @Transactional(readOnly = true)
    public CalcItem one(Long id) {
        InventoryItem it = repo.findById(id).orElseThrow(() -> new NotFoundException("Inventory record " + id + " not found"));
        current.requireScope(it.getPlant());
        return calc.calc(it, settings.thresholds());
    }

    @Transactional
    public CalcItem create(InventoryRequest r) {
        InventoryItem it = new InventoryItem();
        apply(it, r);
        if (repo.findByPlantAndCodeAndStorageLocAndBatch(it.getPlant(), it.getCode(), it.getStorageLoc(), it.getBatch()).isPresent())
            throw new IllegalArgumentException("A record for plant " + it.getPlant() + ", material " + it.getCode()
                    + ", storage location " + it.getStorageLoc() + ", batch " + it.getBatch() + " already exists");
        repo.save(it);
        audit.log("Record added", it.getPlant() + " · " + it.getCode() + " · " + it.getBatch(), "inventory", String.valueOf(it.getId()), null);
        dataQuality.syncInventoryItem(it.getId());
        return calc.calc(it, settings.thresholds());
    }

    @Transactional
    public CalcItem update(Long id, InventoryRequest r) {
        InventoryItem it = repo.findById(id).orElseThrow(() -> new NotFoundException("Inventory record " + id + " not found"));
        current.requireScope(it.getPlant());
        String oldKey = it.itemKey();
        String oldImportKey = it.importKey();
        apply(it, r);
        String newKey = it.itemKey();
        String newImportKey = it.importKey();
        if (!oldImportKey.equals(newImportKey)) {
            repo.findByPlantAndCodeAndStorageLocAndBatch(it.getPlant(), it.getCode(), it.getStorageLoc(), it.getBatch())
                    .filter(o -> !o.getId().equals(id))
                    .ifPresent(o -> { throw new IllegalArgumentException("Another record already uses this plant + code + storage location + batch"); });
        }
        if (!oldKey.equals(newKey)) {
            actions.findByItemKey(oldKey).forEach(a -> a.setItemKey(newKey));   // keep actions linked
        }
        audit.log("Record updated", it.getPlant() + " · " + it.getCode() + " · " + it.getBatch(), "inventory", String.valueOf(id), null);
        dataQuality.syncInventoryItem(id);
        return calc.calc(it, settings.thresholds());
    }

    @Transactional
    public void delete(Long id) {
        InventoryItem it = repo.findById(id).orElseThrow(() -> new NotFoundException("Inventory record " + id + " not found"));
        current.requireScope(it.getPlant());
        repo.delete(it);
        dataQuality.resolveExceptionsForInventory(id);
        audit.log("Record deleted", it.getPlant() + " · " + it.getCode() + " · " + it.getBatch(), "inventory", String.valueOf(id), null);
    }

    /** Validation + normalization rules (port of normRec). */
    private void apply(InventoryItem it, InventoryRequest r) {
        MasterLookup.Ctx ctx = lookup.ctx();
        Plant p = ctx.plant(r.plant()).orElseThrow(() -> new IllegalArgumentException("Plant \"" + r.plant() + "\" is not in the plant master"));
        current.requireScope(p.getName());
        String cat = ctx.category(r.matType());
        if (cat.isEmpty()) throw new IllegalArgumentException("Unknown material category: " + r.matType());
        BigDecimal u = nz(r.unrestrictedQty()), q = nz(r.qualityQty()), b = nz(r.blockedQty());
        if (r.mfgDate() != null && r.expiryDate() != null && r.expiryDate().isBefore(r.mfgDate()))
            throw new IllegalArgumentException("SLED/BBD cannot be earlier than the Date of Manufacture");
        if (b.signum() > 0 && (r.blockReason() == null || r.blockReason().isBlank()))
            throw new IllegalArgumentException("Block reason is required when blocked quantity is present");
        Optional<StorageLocation> location = ctx.sloc(r.storageLoc(), p.getName());
        if (r.storageLoc() != null && !r.storageLoc().isBlank() && location.isEmpty())
            throw new IllegalArgumentException("Storage location \"" + r.storageLoc() + "\" is not in the storage location master");
        it.setPlant(p.getName());
        it.setBuCode(p.getBuCode());
        it.setMatType(cat);
        if ("Consumable".equals(cat)) {
            String d = MasterLookup.dept(r.dept());
            it.setDepartment(d.isEmpty() ? "Other" : d);
        } else it.setDepartment(null);
        it.setSubCategory(trim(r.subCat()));
        it.setCode(r.code().trim());
        it.setName(r.name().trim());
        it.setBatch(r.batch() == null ? "" : r.batch().trim());
        it.setUom(trim(r.uom()));
        String storageLoc = trim(r.storageLoc());
        it.setStorageLoc(location.map(StorageLocation::getName).orElse(storageLoc == null ? "" : storageLoc));
        it.setUnrestrictedQty(u); it.setQualityQty(q); it.setBlockedQty(b);
        it.setUnitCost(r.unitCost());
        it.setReceiptDate(r.receiptDate()); it.setLyingSince(r.lyingSince()); it.setMfgDate(r.mfgDate());
        it.setExpiryDate(r.expiryDate());
        it.setDateType(r.dateType() != null && r.dateType().toLowerCase().contains("retest") ? "Retest" : "Expiry");
        it.setLastIssueDate(r.lastIssueDate());
        it.setBlockReason(trim(r.blockReason())); it.setRemarks(trim(r.remarks()));
    }

    private static BigDecimal nz(BigDecimal v) { return v == null ? BigDecimal.ZERO : v; }
    private static String trim(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    /** Backward-compatible alias; detection rules now live in DataQualityService. Needs a writable
     * transaction so a database that already contains inventory can be backfilled on first load. */
    @Transactional
    public List<Map<String, Object>> dataIssues() { return dataQuality.legacyIssues(); }

    /** Single backend call for the existing Angular Data Entry & Quality screen. The legacy payload
     * recalculates exceptions, so the outer transaction must not be read-only. */
    @Transactional
    public DataQualityResponseDto dataQuality() { return dataQuality.legacyResponse(); }

    /** Approves the selected exception rows through the audited approval service. */
    @Transactional
    public DataQualityResponseDto approveIssues(List<Long> ids, String reason) {
        dataQuality.approve(ids, reason);
        return dataQuality.legacyResponse();
    }

    /** Deletes every visible inventory record; full delete needs data.clear, scoped delete needs data.clear.bu. */
    @Transactional
    public long deleteAllData(String confirmation) {
        if (confirmation == null || !"DELETE ALL".equalsIgnoreCase(confirmation.trim()))
            throw new IllegalArgumentException("Type DELETE ALL to confirm bulk deletion");
        current.requirePerm("data.clear", "data.clear.bu");
        long before = repo.count();
        boolean full = current.can("data.clear");
        Set<String> visible = current.visiblePlants();
        List<InventoryItem> scoped = full ? repo.findAll() : repo.findAll().stream()
                .filter(i -> visible.contains(i.getPlant())).toList();
        if (scoped.isEmpty()) return 0;
        repo.deleteAllInBatch(scoped);
        long deleted = before - repo.count();
        audit.log("Bulk inventory delete", deleted + " record(s) · " + (full ? "all plants" : "authorized plants"),
                "inventory", null, current.username().orElse(null));
        return deleted;
    }
}
