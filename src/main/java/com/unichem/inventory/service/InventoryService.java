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

    /** Returns current system thresholds (agingDays, expiryDays, highValue, etc.). */
    public Thresholds thresholds() {
        return settings.thresholds();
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
        Thresholds t = settings.thresholds();
        Set<String> visible = current.visiblePlants();
        Set<String> inactive = current.inactivePlants();
        Set<String> allowed = current.allowedPlants();
        MasterLookup.Ctx ctx = lookup.ctx();
        return repo.findAll().stream()
                .filter(i -> visible.contains(i.getPlant()) || (!inactive.contains(i.getPlant()) && allowed == null))
                .map(i -> calc.calc(i, t, ctx))
                .filter(x -> f == null || f.test(x))
                .toList();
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
        if (repo.findByPlantAndCodeAndBatch(it.getPlant(), it.getCode(), it.getBatch()).isPresent())
            throw new IllegalArgumentException("A record for plant " + it.getPlant() + ", material " + it.getCode() + ", batch " + it.getBatch() + " already exists");
        repo.save(it);
        audit.log("Record added", it.getPlant() + " · " + it.getCode() + " · " + it.getBatch(), "inventory", String.valueOf(it.getId()), null);
        return calc.calc(it, settings.thresholds());
    }

    @Transactional
    public CalcItem update(Long id, InventoryRequest r) {
        InventoryItem it = repo.findById(id).orElseThrow(() -> new NotFoundException("Inventory record " + id + " not found"));
        current.requireScope(it.getPlant());
        String oldKey = it.itemKey();
        apply(it, r);
        String newKey = it.itemKey();
        if (!oldKey.equals(newKey)) {
            repo.findByPlantAndCodeAndBatch(it.getPlant(), it.getCode(), it.getBatch())
                    .filter(o -> !o.getId().equals(id))
                    .ifPresent(o -> { throw new IllegalArgumentException("Another record already uses this plant + code + batch"); });
            actions.findByItemKey(oldKey).forEach(a -> a.setItemKey(newKey));   // keep actions linked
        }
        audit.log("Record updated", it.getPlant() + " · " + it.getCode() + " · " + it.getBatch(), "inventory", String.valueOf(id), null);
        return calc.calc(it, settings.thresholds());
    }

    @Transactional
    public void delete(Long id) {
        InventoryItem it = repo.findById(id).orElseThrow(() -> new NotFoundException("Inventory record " + id + " not found"));
        current.requireScope(it.getPlant());
        repo.delete(it);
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
        it.setStorageLoc(ctx.sloc(r.storageLoc(), p.getName()).map(StorageLocation::getName).orElse(trim(r.storageLoc())));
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

    /** Data quality exceptions — incomplete data weakens aging, expiry and value KPIs. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> dataIssues() {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> visible = current.visiblePlants();
        for (CalcItem x : calculated(null)) {
            List<String> msgs = new ArrayList<>();
            if (x.unitCost() == 0) msgs.add("Unit cost missing / zero — value cannot be computed");
            if (x.receiptDate() == null && x.lyingSince() == null) msgs.add("GR Posting Date missing — age cannot be computed");
            if (x.matType() != null && SHELF_TYPES.contains(x.matType()) && x.expiryDate() == null) msgs.add("SLED/BBD missing — expiry cannot be monitored");
            if (x.qty() <= 0) msgs.add("Zero stock quantity");
            if (x.mfgDate() != null && x.expiryDate() != null && x.expiryDate().isBefore(x.mfgDate())) msgs.add("SLED/BBD earlier than Date of Manufacture");
            if (!visible.contains(x.plant())) msgs.add("Plant not in plant master");
            for (String m : msgs) out.add(Map.of("id", x.id(), "code", x.code(), "batch", x.batch(), "plant", x.plant(), "issue", m));
        }
        return out;
    }
}
