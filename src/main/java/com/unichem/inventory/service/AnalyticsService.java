package com.unichem.inventory.service;

import com.unichem.inventory.domain.ActionItem;
import com.unichem.inventory.domain.BusinessUnit;
import com.unichem.inventory.domain.Plant;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.BusinessUnitRepository;
import com.unichem.inventory.repo.PlantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

import static com.unichem.inventory.domain.Constants.*;

/** Reporting APIs: dashboard aggregates, comparisons, FIFO/FEFO compliance and the plant × category matrix. */
@Service
@RequiredArgsConstructor
public class AnalyticsService {
    private final InventoryService inventory;
    private final ActionService actions;
    private final SettingsService settings;
    private final PlantRepository plants;
    private final BusinessUnitRepository bus;
    private final CurrentUserService current;

    static double sum(Collection<CalcItem> l, ToDoubleFunction<CalcItem> f) { return l.stream().mapToDouble(f).sum(); }

    public Map<String, Object> agg(List<CalcItem> list, Thresholds t) {
        Map<String, Object> m = new LinkedHashMap<>();
        int totalBatches = distinctBatchCount(list);
        long materialsCount = list.stream().map(CalcItem::code).filter(Objects::nonNull).distinct().count();
        long uN = list.stream().filter(x -> x.unrestrictedQty() > 0).count();
        long qN = list.stream().filter(x -> x.qualityQty() > 0).count();
        long bN = list.stream().filter(x -> x.blockedQty() > 0).count();

        m.put("n", totalBatches);
        m.put("batchCount", totalBatches);
        m.put("totalBatchCount", totalBatches);
        m.put("materials", materialsCount);
        m.put("v", sum(list, CalcItem::value));
        m.put("u", sum(list, CalcItem::uVal));
        m.put("uN", uN);
        m.put("unrestrictedBatchCount", uN);
        m.put("q", sum(list, CalcItem::qVal));
        m.put("qN", qN);
        m.put("qualityBatchCount", qN);
        m.put("b", sum(list, CalcItem::bVal));
        m.put("bN", bN);
        m.put("blockedBatchCount", bN);

        List<CalcItem> aged = list.stream().filter(x -> x.age() != null && x.age() > t.agingDays()).toList();
        List<CalcItem> exp = list.stream().filter(x -> x.rsl() != null && x.rsl() >= 0 && x.rsl() <= t.expiryDays()).toList();
        List<CalcItem> expd = list.stream().filter(x -> x.rsl() != null && x.rsl() < 0).toList();
        List<CalcItem> cons = list.stream().filter(x -> "Consumable".equals(x.matType())).toList();
        List<CalcItem> idle = cons.stream().filter(x -> "Non-Moving".equals(x.consStatus()) || "Long Lying".equals(x.consStatus())).toList();
        List<CalcItem> exc = list.stream().filter(x -> !x.realFlags().isEmpty()).toList();

        m.put("aged", sum(aged, CalcItem::value));
        m.put("agedN", aged.size());
        m.put("agedBatchCount", aged.size());
        m.put("exp", sum(exp, CalcItem::value));
        m.put("expN", exp.size());
        m.put("expiryBatchCount", exp.size());
        m.put("expd", sum(expd, CalcItem::value));
        m.put("expdN", expd.size());
        m.put("expiredBatchCount", expd.size());
        m.put("cons", sum(cons, CalcItem::value));
        m.put("consN", cons.size());
        m.put("consumableBatchCount", cons.size());
        m.put("idle", sum(idle, CalcItem::value));
        m.put("idleN", idle.size());
        m.put("idleBatchCount", idle.size());
        m.put("exc", exc.size());
        m.put("exceptionBatchCount", exc.size());
        m.put("excV", sum(exc, CalcItem::value));
        List<CalcItem> p1Items = exc.stream().filter(x -> "P1".equals(x.prio())).toList();
        List<CalcItem> p2Items = exc.stream().filter(x -> "P2".equals(x.prio())).toList();
        List<CalcItem> p3Items = exc.stream().filter(x -> "P3".equals(x.prio())).toList();
        m.put("p1", (long) p1Items.size());
        m.put("p1Value", sum(p1Items, CalcItem::value));
        m.put("p2", (long) p2Items.size());
        m.put("p2Value", sum(p2Items, CalcItem::value));
        m.put("p3", (long) p3Items.size());
        m.put("p3Value", sum(p3Items, CalcItem::value));
        return m;
    }

    /** Distinct batch count matching itemKey (plant|code|batch) so duplicate rows never double-count. */
    private static int distinctBatchCount(List<CalcItem> list) {
        if (list == null || list.isEmpty()) return 0;
        Set<String> keys = new HashSet<>(list.size() * 2);
        int fallback = 0;
        for (CalcItem x : list) {
            if (x.itemKey() != null && !x.itemKey().isBlank()) {
                keys.add(x.itemKey());
            } else {
                fallback++;
            }
        }
        return keys.size() + fallback;
    }

    /**
     * Aggregates the two Visibility cards from the same filtered CalcItem rows used by every other
     * dashboard KPI. This avoids a second full-table database scan on every filter change while
     * keeping the value/count pair backend-owned and filter-aware.
     */
    private void applyConsumableKpis(Map<String, Object> totals, List<CalcItem> filtered, Thresholds t) {
        LocalDate asOf = LocalDate.now();
        LocalDate agingCutoff = asOf.minusDays(t.agingDays());
        LocalDate lyingCutoff = asOf.minusDays(t.longLyingDays());
        long agingCount = 0;
        long lyingCount = 0;
        double agingValue = 0D;
        double lyingValue = 0D;

        for (CalcItem x : filtered) {
            if (x == null || !"Consumable".equalsIgnoreCase(x.matType()) || x.lying() == null) {
                continue;
            }
            boolean longLying = x.lying().isBefore(lyingCutoff);
            if (longLying) {
                lyingCount++;
                lyingValue += x.value();
            } else if (x.lying().isBefore(agingCutoff)
                    && !(x.idle() != null && x.idle() > t.nonMovingDays())) {
                // Non-moving and long-lying take precedence, matching the existing CalcService rule.
                agingCount++;
                agingValue += x.value();
            }
        }

        totals.put("consumableAging", consumableKpi(agingCount, agingValue));
        totals.put("consumableAgingN", agingCount);
        totals.put("consumableAgingValue", agingValue);
        totals.put("consumablesLying", consumableKpi(lyingCount, lyingValue));
        totals.put("consumablesLyingN", lyingCount);
        totals.put("consumablesLyingValue", lyingValue);
    }

    /** Explicit backend contract: value (₹ Crore), count and unit from the same aggregated rows. */
    private static Map<String, Object> consumableKpi(long count, double valueRupees) {
        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("value", Math.round(valueRupees / 10_000_000D * 100D) / 100D);
        kpi.put("count", count);
        kpi.put("unit", "items");
        kpi.put("valueRupees", valueRupees);
        kpi.put("rawValue", valueRupees);
        return kpi;
    }

    /** FIFO / FEFO: a batch fails when a later-expiring (or later-received) batch of the same material was issued after it was received. */
    public Map<Long, String> fefo(List<CalcItem> all) {
        Map<String, List<CalcItem>> g = all.stream().collect(Collectors.groupingBy(x -> x.plant() + "|" + x.code()));
        Map<Long, String> res = new HashMap<>();
        for (List<CalcItem> arr : g.values()) {
            for (CalcItem x : arr) {
                if (arr.size() < 2 || x.unrestrictedQty() <= 0 || (x.expiryDate() == null && x.receiptDate() == null)) { res.put(x.id(), "NA"); continue; }
                boolean byExp = x.expiryDate() != null;
                LocalDate avail = x.receiptDate() != null ? x.receiptDate() : LocalDate.MIN;
                boolean viol = arr.stream().anyMatch(o -> o != x && o.lastIssueDate() != null && !o.lastIssueDate().isBefore(avail)
                        && (byExp ? (o.expiryDate() != null && o.expiryDate().isAfter(x.expiryDate()))
                                  : (o.receiptDate() != null && o.receiptDate().isAfter(x.receiptDate())))
                        && (x.lastIssueDate() == null || x.lastIssueDate().isBefore(o.lastIssueDate())));
                res.put(x.id(), viol ? "FAIL" : "OK");
            }
        }
        return res;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> dashboard(InventoryService.Filter f) {
        Thresholds t = settings.thresholds();
        List<CalcItem> all = inventory.calculated(null);
        List<CalcItem> d = all.stream().filter(f::test).toList();
        Map<Long, String> fefo = fefo(all);
        String bu = InventoryService.Filter.all(f.bu()) ? "All" : f.bu();
        String plant = InventoryService.Filter.all(f.plant()) ? "All" : f.plant();
        String level = !"All".equals(plant) ? "unit" : !"All".equals(bu) ? "bu" : "org";

        List<ActionItem> acts = scopedActions(bu, plant);

        Map<String, Object> totalsMap = agg(d, t);
        applyConsumableKpis(totalsMap, d, t);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", level); out.put("bu", bu); out.put("plant", plant); out.put("thresholds", t);
        out.put("totals", totalsMap);
        out.put("batchCount", totalsMap.get("batchCount"));
        out.put("totalBatchCount", totalsMap.get("totalBatchCount"));
        out.put("hiddenRecords", inventory.hiddenRecordCount());
        out.put("unrestrictedBatchCount", totalsMap.get("unrestrictedBatchCount"));
        out.put("qualityBatchCount", totalsMap.get("qualityBatchCount"));
        out.put("blockedBatchCount", totalsMap.get("blockedBatchCount"));

        // children of the current level (drill-down cards + comparison table)
        List<Map<String, Object>> kids = new ArrayList<>();
        Set<String> visible = current.visiblePlants();
        List<Plant> plantList = plants.findAllByOrderBySortOrderAscNameAsc().stream().filter(p -> visible.contains(p.getName())).toList();
        List<BusinessUnit> activeBus = bus.findByActiveTrueOrderByOrderAsc();
        Map<String, BusinessUnit> buByCode = new LinkedHashMap<>();
        for (BusinessUnit b : activeBus) {
            if (b.isActive()) buByCode.put(b.getCode(), b);
        }
        double overallVal = ((Number) totalsMap.get("v")).doubleValue();
        if ("org".equals(level)) {
            List<String> buCodes = new ArrayList<>(buByCode.keySet());
            plantList.stream().map(Plant::getBuCode).distinct().forEach(b -> {
                if (!buCodes.contains(b)) buCodes.add(b);
            });
            buCodes.forEach(b -> {
                String sub = plantList.stream().filter(p -> p.getBuCode().equals(b)).map(Plant::getName).collect(Collectors.joining(" · "));
                if (sub.isEmpty()) sub = "No active plants";
                Map<String, Object> k = kid(b, "bu", sub, d.stream().filter(x -> b.equals(x.bu())).toList(), acts.stream().filter(a -> b.equals(a.getBuCode())).toList(), t);
                BusinessUnit bm = buByCode.get(b);
                k.put("businessUnitId", bm != null ? bm.getId() : null);
                k.put("businessUnitCode", b);
                k.put("businessUnitName", bm != null && bm.getName() != null ? bm.getName() : b);
                double kidVal = ((Number) ((Map<?, ?>) k.get("agg")).get("v")).doubleValue();
                k.put("share", overallVal > 0 ? (kidVal * 100.0) / overallVal : 0.0);
                kids.add(k);
            });
        } else if ("bu".equals(level)) {
            plantList.stream().filter(p -> p.getBuCode().equals(bu)).forEach(p -> kids.add(kid(p.getName(), "unit",
                    p.getSapCode() == null ? bu : "SAP " + p.getSapCode(), d.stream().filter(x -> p.getName().equals(x.plant())).toList(),
                    acts.stream().filter(a -> p.getName().equals(a.getPlant())).toList(), t)));
        } else {
            // For unit level, compute the full list of storage locations for the plant (without loc filter)
            // so children list remains complete and available for selection/display
            List<CalcItem> plantItems = all.stream().filter(x -> {
                if (!InventoryService.Filter.all(f.bu()) && !f.bu().equals(x.bu())) return false;
                if (!InventoryService.Filter.all(f.plant()) && !f.plant().equals(x.plant())) return false;
                if (!InventoryService.Filter.all(f.cat())) {
                    if ("Goods".equals(f.cat()) ? "Consumable".equals(x.matType()) : !f.cat().equals(x.matType())) return false;
                }
                return true;
            }).toList();

            plantItems.stream().map(x -> x.storageLoc() == null ? "Unassigned" : x.storageLoc()).distinct().forEach(l -> kids.add(kid(l, "loc", "Storage location",
                    plantItems.stream().filter(x -> l.equals(x.storageLoc() == null ? "Unassigned" : x.storageLoc())).toList(), List.of(), t)));
            kids.sort(Comparator.comparingDouble((Map<String, Object> k) -> (double) ((Map<?, ?>) k.get("agg")).get("v")).reversed());
        }
        out.put("children", kids);

        // Business Unit-wise Comparison data (shared across dashboard & /api/dashboard/business-unit-comparison)
        BusinessUnitComparisonResponseDto buComp = buildBusinessUnitComparison(d, acts, plantList, buByCode, totalsMap, f, null, t);
        out.put("businessUnitComparison", buComp.businessUnits());
        out.put("businessUnitComparisonTotal", buComp.total());

        // Visibility — category × stock status (with batchCount per category and per status).
        // Categories come from the filtered inventory rows (resolved by CalcService), never a fixed list.
        out.put("byCategory", groupByCategory(d).entrySet().stream().map(e -> {
            String c = e.getKey();
            List<CalcItem> r = e.getValue();
            long uCount = r.stream().filter(x -> x.unrestrictedQty() > 0).count();
            long qCount = r.stream().filter(x -> x.qualityQty() > 0).count();
            long bCount = r.stream().filter(x -> x.blockedQty() > 0).count();
            double uVal = sum(r, CalcItem::uVal);
            double qVal = sum(r, CalcItem::qVal);
            double bVal = sum(r, CalcItem::bVal);
            double totVal = sum(r, CalcItem::value);
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("category", c);
            cm.put("c", c);
            cm.put("short", SHORT.getOrDefault(c, c));
            cm.put("shortCode", SHORT.getOrDefault(c, c));
            cm.put("n", r.size());
            cm.put("batchCount", r.size());
            cm.put("u", uVal);
            cm.put("unrestrictedValue", uVal);
            cm.put("uN", uCount);
            cm.put("unrestrictedBatchCount", uCount);
            cm.put("q", qVal);
            cm.put("qualityValue", qVal);
            cm.put("qN", qCount);
            cm.put("qualityBatchCount", qCount);
            cm.put("b", bVal);
            cm.put("blockedValue", bVal);
            cm.put("bN", bCount);
            cm.put("blockedBatchCount", bCount);
            cm.put("v", totVal);
            cm.put("totalValue", totVal);
            return cm;
        }).sorted(Comparator.comparingDouble((Map<String, Object> r) -> ((Number) r.get("totalValue")).doubleValue()).reversed())
                .toList());

        // Category-wise position uses exactly the same filtered rows and actions as the location-wise children.
        out.put("categoryPosition", buildCategoryPosition(d, acts, t, totalsMap, bu, plant, level));
        double totalVal = ((Number) totalsMap.get("v")).doubleValue();
        double uTotalVal = ((Number) totalsMap.get("u")).doubleValue();
        double qTotalVal = ((Number) totalsMap.get("q")).doubleValue();
        double bTotalVal = ((Number) totalsMap.get("b")).doubleValue();
        out.put("byStatus", List.of(
                Map.of("status", "Unrestricted", "value", uTotalVal, "batchCount", totalsMap.get("unrestrictedBatchCount"), "n", totalsMap.get("uN"),
                        "percentageOfTotalValue", totalVal > 0 ? (uTotalVal * 100.0) / totalVal : 0.0),
                Map.of("status", "Quality", "value", qTotalVal, "batchCount", totalsMap.get("qualityBatchCount"), "n", totalsMap.get("qN"),
                        "percentageOfTotalValue", totalVal > 0 ? (qTotalVal * 100.0) / totalVal : 0.0),
                Map.of("status", "Blocked", "value", bTotalVal, "batchCount", totalsMap.get("blockedBatchCount"), "n", totalsMap.get("bN"),
                        "percentageOfTotalValue", totalVal > 0 ? (bTotalVal * 100.0) / totalVal : 0.0)
        ));
        out.put("aging", Arrays.stream(CalcService.BUCKETS).map(b -> {
            List<CalcItem> r = d.stream().filter(x -> b.equals(x.bucket())).toList();
            return Map.of("bucket", b, "n", r.size(), "batchCount", r.size(), "v", sum(r, CalcItem::value));
        }).toList());
        List<String> bands = List.of("Expired", "≤30", "31–90", "91–" + t.expiryDays());
        out.put("expiryBands", bands.stream().map(b -> {
            List<CalcItem> r = d.stream().filter(x -> b.equals(x.band())).toList();
            return Map.of("band", b, "n", r.size(), "batchCount", r.size(), "v", sum(r, CalcItem::value));
        }).toList());
        out.put("consumablesByDept", DEPTS.stream().map(dp -> {
            List<CalcItem> r = d.stream().filter(x -> dp.equals(x.dept())).toList();
            long idle = r.stream().filter(x -> (x.age() != null && x.age() > t.longLyingDays()) || "Non-Moving".equals(x.consStatus())).count();
            return Map.of("dept", dp, "n", r.size(), "batchCount", r.size(), "v", sum(r, CalcItem::value), "idle", idle);
        }).toList());

        // Identification & prioritization
        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : acts) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }
        Set<String> openKeys = openActionsByKey.keySet();

        List<AlertExceptionSummaryDto> alertDtos = buildAlertSummaries(d, t, fefo);
        out.put("alerts", alertDtos);

        List<PriorityLevelSummaryDto> prioritySummary = buildPrioritySummaries(d);
        out.put("prioritySummary", prioritySummary);

        List<PriorityExceptionItemDto> allPriorityExceptions = d.stream()
                .filter(x -> !x.realFlags().isEmpty())
                .sorted(Comparator.comparingInt(CalcItem::score).reversed()
                        .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed()))
                .map(x -> toPriorityExceptionItem(x, t, fefo, openActionsByKey, level))
                .toList();

        List<PriorityExceptionItemDto> top10 = allPriorityExceptions.stream().limit(10).toList();
        out.put("topExceptions", top10);
        out.put("priorityExceptions", new PriorityExceptionPageDto(
                top10, top10, 0, 0, 10, 10, allPriorityExceptions.size(),
                allPriorityExceptions.isEmpty() ? 0 : (int) Math.ceil(allPriorityExceptions.size() / 10.0),
                allPriorityExceptions.stream().mapToDouble(PriorityExceptionItemDto::value).sum(),
                "All", "All"
        ));

        FifoFefoComplianceDto fefoDto = buildFifoFefoCompliance(d, fefo);
        out.put("fefo", fefoDto);
        out.put("fifoFefoCompliance", fefoDto);

        // Ownership → Action → Closure pipeline
        OwnershipActionClosureDashboardDto oac = buildOwnershipActionClosure(d, acts, level, bu, plant, 6);
        out.put("pipeline", oac.summary());
        out.put("ownershipSummary", oac.summary());
        out.put("byFunction", oac.ownershipByFunction());
        out.put("ownershipByFunction", oac.ownershipByFunction());
        out.put("upcoming", oac.upcomingActions());
        out.put("upcomingActions", oac.upcomingActions());
        out.put("fefoStatus", fefo);
        return out;
    }

    /**
     * Dedicated Inventory Position API grouped by the dynamic material Category field.
     * It shares the exact filtered CalcItem rows and aggregation rules used by the dashboard's
     * location-wise position, so only the grouping dimension differs.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> categoryPosition(InventoryService.Filter f) {
        Thresholds t = settings.thresholds();
        List<CalcItem> d = inventory.calculated(f).stream().filter(f::test).toList();
        String bu = InventoryService.Filter.all(f.bu()) ? "All" : f.bu();
        String plant = InventoryService.Filter.all(f.plant()) ? "All" : f.plant();
        String level = !"All".equals(plant) ? "unit" : !"All".equals(bu) ? "bu" : "org";
        List<ActionItem> acts = scopedActions(bu, plant);
        Map<String, Object> totals = agg(d, t);
        return buildCategoryPosition(d, acts, t, totals, bu, plant, level);
    }

    private Map<String, Object> buildCategoryPosition(
            List<CalcItem> d,
            List<ActionItem> acts,
            Thresholds t,
            Map<String, Object> totals,
            String bu,
            String plant,
            String level) {
        Map<String, List<CalcItem>> groups = groupByCategory(d);
        Map<String, String> categoryByItemKey = new HashMap<>();
        for (CalcItem x : d) {
            if (x.itemKey() != null && !x.itemKey().isBlank()) {
                categoryByItemKey.putIfAbsent(x.itemKey(), categoryOf(x));
            }
        }
        Map<String, long[]> actionCounts = new HashMap<>();
        for (ActionItem a : acts) {
            String category = a.getItemKey() == null ? null : categoryByItemKey.get(a.getItemKey());
            if (category == null) continue;
            long[] counts = actionCounts.computeIfAbsent(category, k -> new long[2]);
            if (!"Closed".equals(a.getStage())) counts[0]++;
            if (ActionService.overdue(a)) counts[1]++;
        }

        double overallValue = totals.get("v") instanceof Number n ? n.doubleValue() : 0D;
        List<Map<String, Object>> rows = groups.entrySet().stream().map(e -> {
            String category = e.getKey();
            Map<String, Object> agg = agg(e.getValue(), t);
            double value = ((Number) agg.get("v")).doubleValue();
            long[] counts = actionCounts.getOrDefault(category, new long[2]);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("category", category);
            row.put("label", category);
            row.put("key", category);
            row.put("batches", agg.get("batchCount"));
            row.put("batchCount", agg.get("batchCount"));
            row.put("n", agg.get("batchCount"));
            row.put("totalValue", value);
            row.put("v", value);
            row.put("share", overallValue > 0 ? (value * 100.0) / overallValue : 0.0);
            row.put("unrestricted", agg.get("u"));
            row.put("unrestrictedValue", agg.get("u"));
            row.put("u", agg.get("u"));
            row.put("quality", agg.get("q"));
            row.put("qualityValue", agg.get("q"));
            row.put("q", agg.get("q"));
            row.put("blocked", agg.get("b"));
            row.put("blockedValue", agg.get("b"));
            row.put("b", agg.get("b"));
            row.put("agedOver180", agg.get("aged"));
            row.put("aged", agg.get("aged"));
            row.put("expiryWithin180", agg.get("exp"));
            row.put("exp", agg.get("exp"));
            row.put("expired", agg.get("expd"));
            row.put("expd", agg.get("expd"));
            row.put("consumables", agg.get("cons"));
            row.put("cons", agg.get("cons"));
            row.put("exceptions", agg.get("exc"));
            row.put("exc", agg.get("exc"));
            row.put("open", counts[0]);
            row.put("overdue", counts[1]);
            return row;
        }).sorted(Comparator.comparingDouble((Map<String, Object> r) -> ((Number) r.get("totalValue")).doubleValue()).reversed())
                .toList();

        long open = rows.stream().mapToLong(r -> ((Number) r.get("open")).longValue()).sum();
        long overdue = rows.stream().mapToLong(r -> ((Number) r.get("overdue")).longValue()).sum();
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("category", "Total");
        total.put("label", positionTotalLabel(bu, plant));
        total.put("unit", settingOrDefault("currency", "INR"));
        total.put("batches", totals.get("batchCount"));
        total.put("batchCount", totals.get("batchCount"));
        total.put("n", totals.get("batchCount"));
        total.put("totalValue", overallValue);
        total.put("v", overallValue);
        total.put("share", overallValue > 0 ? 100.0 : 0.0);
        total.put("unrestricted", totals.get("u"));
        total.put("unrestrictedValue", totals.get("u"));
        total.put("u", totals.get("u"));
        total.put("quality", totals.get("q"));
        total.put("qualityValue", totals.get("q"));
        total.put("q", totals.get("q"));
        total.put("blocked", totals.get("b"));
        total.put("blockedValue", totals.get("b"));
        total.put("b", totals.get("b"));
        total.put("agedOver180", totals.get("aged"));
        total.put("aged", totals.get("aged"));
        total.put("expiryWithin180", totals.get("exp"));
        total.put("exp", totals.get("exp"));
        total.put("expired", totals.get("expd"));
        total.put("expd", totals.get("expd"));
        total.put("consumables", totals.get("cons"));
        total.put("cons", totals.get("cons"));
        total.put("exceptions", totals.get("exc"));
        total.put("exc", totals.get("exc"));
        total.put("open", open);
        total.put("overdue", overdue);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", level);
        out.put("bu", bu);
        out.put("plant", plant);
        out.put("thresholds", t);
        out.put("rows", rows);
        out.put("total", total);
        return out;
    }

    private List<ActionItem> scopedActions(String bu, String plant) {
        return actions.visible().stream()
                .filter(a -> "All".equals(bu) || bu.equals(a.getBuCode()))
                .filter(a -> "All".equals(plant) || plant.equals(a.getPlant())).toList();
    }

    private String positionTotalLabel(String bu, String plant) {
        if (!"All".equals(plant)) return plant;
        if (!"All".equals(bu)) return bu;
        String company = settingOrDefault("companyName", "Entire Organization");
        return company.isBlank() ? "Entire Organization" : company;
    }

    private String settingOrDefault(String key, String fallback) {
        String value = settings.get(key, fallback);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String categoryOf(CalcItem x) {
        String category = x == null ? null : x.matType();
        return category == null || category.isBlank() ? "Unassigned" : category.trim();
    }

    private static Map<String, List<CalcItem>> groupByCategory(List<CalcItem> items) {
        Map<String, List<CalcItem>> groups = new LinkedHashMap<>();
        for (CalcItem x : items) {
            groups.computeIfAbsent(categoryOf(x), k -> new ArrayList<>()).add(x);
        }
        return groups;
    }

    private Map<String, Object> kid(String key, String kind, String sub, List<CalcItem> l, List<ActionItem> acts, Thresholds t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key); m.put("kind", kind); m.put("sub", sub); m.put("agg", agg(l, t));
        m.put("open", acts.stream().filter(a -> !"Closed".equals(a.getStage())).count());
        m.put("overdue", acts.stream().filter(ActionService::overdue).count());
        return m;
    }

    // ---------------- Identification & Prioritization APIs ----------------

    private List<AlertExceptionSummaryDto> buildAlertSummaries(List<CalcItem> d, Thresholds t, Map<Long, String> fefo) {
        List<AlertExceptionSummaryDto> list = new ArrayList<>(7);
        addAlertDto(list, "EXPIRED_30", "expiry", "Expired / expiry ≤30 days", "Critical", d, x -> x.rsl() != null && x.rsl() <= 30);
        addAlertDto(list, "BLOCKED", "blocked", "Blocked batches", "Critical", d, x -> x.blockedQty() > 0);
        addAlertDto(list, "HIGH_VALUE_AGED", "hvaged", "High-value + aged", "High", d, x -> x.age() != null && x.age() > t.agingDays() && x.value() >= t.highValue());
        addAlertDto(list, "BLOCKED_RESTRICTED_AGED", "braged", "Blocked / restricted + aged", "High", d, x -> x.age() != null && x.age() > t.agingDays() && x.restricted());
        addAlertDto(list, "AGED_OVER_180", "aged", "Aged > " + t.agingDays() + " days", "Medium", d, x -> x.age() != null && x.age() > t.agingDays());
        addAlertDto(list, "IDLE_CONSUMABLES", "idle", "Non-moving / long-lying consumables", "Medium", d, x -> "Non-Moving".equals(x.consStatus()) || "Long Lying".equals(x.consStatus()));
        addAlertDto(list, "FIFO_FEFO", "fefo", "FIFO / FEFO exceptions", "Monitor", d, x -> "FAIL".equals(fefo.get(x.id())));
        return list;
    }

    private void addAlertDto(
            List<AlertExceptionSummaryDto> out,
            String alertType,
            String key,
            String title,
            String severity,
            List<CalcItem> d,
            Predicate<CalcItem> p) {
        List<CalcItem> l = d.stream().filter(p).toList();
        long n = l.size();
        double v = sum(l, CalcItem::value);
        out.add(new AlertExceptionSummaryDto(alertType, key, title, title, n, n, v, v, severity.toUpperCase(), severity));
    }

    private List<PriorityLevelSummaryDto> buildPrioritySummaries(List<CalcItem> d) {
        List<CalcItem> exc = d.stream().filter(x -> !x.realFlags().isEmpty()).toList();
        List<PriorityLevelSummaryDto> list = new ArrayList<>(3);
        for (String p : List.of("P1", "P2", "P3")) {
            List<CalcItem> matching = exc.stream().filter(x -> p.equals(x.prio())).toList();
            long cnt = matching.size();
            double val = sum(matching, CalcItem::value);
            list.add(new PriorityLevelSummaryDto(p, cnt, cnt, val, val));
        }
        return list;
    }

    private FifoFefoComplianceDto buildFifoFefoCompliance(List<CalcItem> d, Map<Long, String> fefo) {
        long ok = 0L;
        long fail = 0L;
        double failVal = 0.0;
        for (CalcItem x : d) {
            String st = fefo.getOrDefault(x.id(), "NA");
            if ("OK".equals(st)) {
                ok++;
            } else if ("FAIL".equals(st)) {
                fail++;
                failVal += x.value();
            }
        }
        long na = d.size() - ok - fail;
        long totalApplicable = ok + fail;
        double pct = totalApplicable == 0 ? 100.0 : (ok * 100.0) / totalApplicable;
        return new FifoFefoComplianceDto(
                pct, pct, ok, ok, fail, fail, na, na, totalApplicable, d.size(), failVal, 95.0
        );
    }

    public static boolean matchesAlertFilter(CalcItem x, String alertParam, Thresholds t, Map<Long, String> fefo) {
        if (alertParam == null || alertParam.isBlank() || "All".equalsIgnoreCase(alertParam.trim())) {
            return true;
        }
        String a = alertParam.trim().toUpperCase().replace('-', '_');
        return switch (a) {
            case "EXPIRY", "EXPIRED_30", "EXPIRED" -> x.rsl() != null && x.rsl() <= 30;
            case "BLOCKED" -> x.blockedQty() > 0;
            case "HVAGED", "HIGH_VALUE_AGED" -> x.age() != null && x.age() > t.agingDays() && x.value() >= t.highValue();
            case "BRAGED", "BLOCKED_RESTRICTED_AGED" -> x.age() != null && x.age() > t.agingDays() && x.restricted();
            case "AGED", "AGED_OVER_180" -> x.age() != null && x.age() > t.agingDays();
            case "IDLE", "IDLE_CONSUMABLES" -> "Non-Moving".equals(x.consStatus()) || "Long Lying".equals(x.consStatus());
            case "FEFO", "FIFO", "FIFO_FEFO" -> fefo != null && "FAIL".equals(fefo.get(x.id()));
            default -> true;
        };
    }

    private PriorityExceptionItemDto toPriorityExceptionItem(
            CalcItem x,
            Thresholds t,
            Map<Long, String> fefo,
            Map<String, ActionItem> openActionsByKey,
            String level) {
        List<String> rFlags = new ArrayList<>(x.realFlags());
        String fefoSt = fefo != null ? fefo.getOrDefault(x.id(), "NA") : "NA";
        boolean isFefoFail = "FAIL".equals(fefoSt);

        List<String> labels = new ArrayList<>();
        for (String fl : rFlags) {
            labels.add(CalcService.flagLabel(fl, t));
        }
        if (x.flags() != null && x.flags().contains("HV") && x.age() != null && x.age() > t.agingDays()) {
            // High-value aged category
            if (!labels.contains("High-value aged")) {
                labels.add("High-value aged");
            }
        }
        if (isFefoFail) {
            String fefoLabel = x.expiryDate() != null ? "FEFO exception" : "FIFO exception";
            labels.add(fefoLabel);
        }

        String primaryFlag = !rFlags.isEmpty() ? rFlags.get(0) : (isFefoFail ? (x.expiryDate() != null ? "FEFO" : "FIFO") : "NONE");
        String primaryLabel = !rFlags.isEmpty()
                ? CalcService.flagLabel(rFlags.get(0), t)
                : (!labels.isEmpty() ? labels.get(0) : "None");

        // Additional exceptions count matches existing Angular UI: realFlags.length > 1 ? (realFlags.length - 1) : 0
        int totalReal = !rFlags.isEmpty() ? rFlags.size() : labels.size();
        int additionalCount = Math.max(0, totalReal - 1);
        String exceptionDisplay = additionalCount > 0 ? (primaryLabel + " +" + additionalCount) : primaryLabel;

        ActionItem openAct = (x.itemKey() != null && openActionsByKey != null) ? openActionsByKey.get(x.itemKey()) : null;
        boolean owned = openAct != null;
        String ownerFn = openAct != null ? openAct.getFunctionName() : null;
        String ownerPerson = openAct != null ? openAct.getPerson() : null;
        String owner = null;
        if (openAct != null) {
            if (ownerFn != null && !ownerFn.isBlank() && ownerPerson != null && !ownerPerson.isBlank()) {
                owner = ownerFn + " · " + ownerPerson;
            } else if (ownerFn != null && !ownerFn.isBlank()) {
                owner = ownerFn;
            } else if (ownerPerson != null && !ownerPerson.isBlank()) {
                owner = ownerPerson;
            } else {
                owner = "Owned";
            }
        }

        String suggestedFn = ActionService.defaultFn(x);
        String[] suggested = ActionService.suggest(x);
        String unitDisplay = "unit".equalsIgnoreCase(level)
                ? (x.storageLoc() != null && !x.storageLoc().isBlank() ? x.storageLoc() : x.plant())
                : x.plant();
        String effectivePrio = x.prio() != null ? x.prio() : (isFefoFail ? "P3" : null);

        return new PriorityExceptionItemDto(
                x.id(),
                x.itemKey(),
                effectivePrio,
                effectivePrio,
                x.score(),
                x.name(),
                x.name(),
                x.code(),
                x.code(),
                x.batch(),
                x.bu(),
                unitDisplay,
                x.plant(),
                x.storageLoc(),
                x.matType(),
                x.matType(),
                primaryLabel,
                primaryFlag,
                additionalCount,
                additionalCount,
                totalReal,
                exceptionDisplay,
                labels,
                x.flags(),
                rFlags,
                x.value(),
                x.qty(),
                x.uom(),
                x.age(),
                x.rsl(),
                fefoSt,
                owner,
                ownerFn != null ? ownerFn : owner,
                ownerFn,
                ownerPerson,
                openAct != null ? openAct.getId() : null,
                openAct != null ? openAct.getPlan() : null,
                openAct != null ? openAct.getStage() : null,
                openAct != null ? openAct.getTargetDate() : null,
                owned,
                suggestedFn,
                suggested[0],
                suggested[1],
                x
        );
    }

    /**
     * Paginated Priority Exceptions endpoint supporting filtering by priority (P1, P2, P3, All)
     * and alertType (expiry, blocked, hvaged, braged, aged, idle, fefo, All).
     */
    @Transactional(readOnly = true)
    public PriorityExceptionPageDto priorityExceptionsPage(
            InventoryService.Filter f,
            String prioParam,
            String alertTypeParam,
            int page,
            int size) {
        return identificationPrioritization(f, prioParam, alertTypeParam, page, size).priorityExceptions();
    }

    /**
     * Consolidated Identification & Prioritization dashboard response:
     * - 7 Key Alerts & Exceptions (Expired/expiry <=30d, Blocked, High-value+aged, Blocked/restricted+aged, Aged >180d, Non-moving/long-lying consumables, FIFO/FEFO exceptions)
     * - Priority Summary (P1, P2, P3 counts and values)
     * - Paginated Priority Exceptions ranked by risk score & value, with owner/action linkage
     * - FIFO / FEFO Compliance metrics (compliancePercentage, compliantCount, exceptionCount, notApplicableCount, totalApplicableCount).
     */
    @Transactional(readOnly = true)
    public IdentificationPrioritizationResponseDto identificationPrioritization(
            InventoryService.Filter f,
            String prioParam,
            String alertTypeParam,
            int page,
            int size) {
        Thresholds t = settings.thresholds();
        List<CalcItem> all = inventory.calculated(null);
        List<CalcItem> d = (f == null) ? all : all.stream().filter(f::test).toList();
        Map<Long, String> fefo = fefo(all);

        String bu = (f == null || InventoryService.Filter.all(f.bu())) ? "All" : f.bu().trim();
        String plant = (f == null || InventoryService.Filter.all(f.plant())) ? "All" : f.plant().trim();
        String level = !"All".equals(plant) ? "unit" : (!"All".equals(bu) ? "bu" : "org");

        List<ActionItem> acts = actions.visible().stream()
                .filter(a -> "All".equals(bu) || bu.equalsIgnoreCase(a.getBuCode()))
                .filter(a -> "All".equals(plant) || plant.equalsIgnoreCase(a.getPlant()))
                .toList();

        Map<String, ActionItem> openActionsByKey = new HashMap<>();
        for (ActionItem a : acts) {
            if (!"Closed".equals(a.getStage()) && a.getItemKey() != null && !a.getItemKey().isBlank()) {
                openActionsByKey.putIfAbsent(a.getItemKey(), a);
            }
        }

        List<AlertExceptionSummaryDto> alerts = buildAlertSummaries(d, t, fefo);
        List<PriorityLevelSummaryDto> prioritySummary = buildPrioritySummaries(d);
        FifoFefoComplianceDto fifoFefo = buildFifoFefoCompliance(d, fefo);

        String normPrio = (prioParam == null || prioParam.isBlank() || "All".equalsIgnoreCase(prioParam.trim()))
                ? "All"
                : prioParam.trim().toUpperCase();
        String normAlert = (alertTypeParam == null || alertTypeParam.isBlank() || "All".equalsIgnoreCase(alertTypeParam.trim()))
                ? "All"
                : alertTypeParam.trim();

        boolean isFefoAlertFilter = "FEFO".equalsIgnoreCase(normAlert)
                || "FIFO".equalsIgnoreCase(normAlert)
                || "FIFO_FEFO".equalsIgnoreCase(normAlert);

        List<PriorityExceptionItemDto> matchingExceptions = d.stream()
                .filter(x -> !x.realFlags().isEmpty() || (isFefoAlertFilter && "FAIL".equals(fefo.get(x.id()))))
                .filter(x -> "All".equals(normPrio) || normPrio.equalsIgnoreCase(x.prio()))
                .filter(x -> matchesAlertFilter(x, normAlert, t, fefo))
                .sorted(Comparator.comparingInt(CalcItem::score).reversed()
                        .thenComparing(Comparator.comparingDouble(CalcItem::value).reversed()))
                .map(x -> toPriorityExceptionItem(x, t, fefo, openActionsByKey, level))
                .toList();

        long totalElements = matchingExceptions.size();
        double totalAtRiskVal = matchingExceptions.stream().mapToDouble(PriorityExceptionItemDto::value).sum();
        int safePage = Math.max(0, page);
        int safeSize = size <= 0 ? 10 : Math.min(size, 1000);
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / safeSize);
        int fromIdx = (int) Math.min((long) safePage * safeSize, totalElements);
        int toIdx = (int) Math.min((long) fromIdx + safeSize, totalElements);
        List<PriorityExceptionItemDto> pageContent = matchingExceptions.subList(fromIdx, toIdx);

        PriorityExceptionPageDto exceptionPage = new PriorityExceptionPageDto(
                pageContent,
                pageContent,
                safePage,
                safePage,
                safeSize,
                safeSize,
                totalElements,
                totalPages,
                totalAtRiskVal,
                normPrio,
                normAlert
        );

        List<PriorityExceptionItemDto> top10 = matchingExceptions.stream().limit(10).toList();

        List<CalcItem> allExc = d.stream().filter(x -> !x.realFlags().isEmpty()).toList();
        long totalExcCount = allExc.size();
        double totalExcVal = sum(allExc, CalcItem::value);

        PriorityLevelSummaryDto p1Sum = prioritySummary.get(0);
        PriorityLevelSummaryDto p2Sum = prioritySummary.get(1);
        PriorityLevelSummaryDto p3Sum = prioritySummary.get(2);

        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String scopeTitle = !"All".equals(plant) ? plant : (!"All".equals(bu) ? bu + " BU" : orgName);

        return new IdentificationPrioritizationResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                bu,
                plant,
                t,
                totalExcCount,
                totalExcVal,
                p1Sum.count(),
                p1Sum.value(),
                p2Sum.count(),
                p2Sum.value(),
                p3Sum.count(),
                p3Sum.value(),
                alerts,
                prioritySummary,
                exceptionPage,
                top10,
                fifoFefo,
                fifoFefo
        );
    }

    // ---------------- Ownership -> Action -> Closure Dashboard APIs ----------------

    /**
     * Consolidated Ownership -> Action -> Closure dashboard endpoint.
     */
    @Transactional(readOnly = true)
    public OwnershipActionClosureDashboardDto ownershipActionClosureDashboard(
            InventoryService.Filter f,
            Integer upcomingLimit) {
        List<CalcItem> all = inventory.calculated(null);
        List<CalcItem> d = (f == null) ? all : all.stream().filter(f::test).toList();
        String bu = (f == null || InventoryService.Filter.all(f.bu())) ? "All" : f.bu().trim();
        String plant = (f == null || InventoryService.Filter.all(f.plant())) ? "All" : f.plant().trim();
        String level = !"All".equals(plant) ? "unit" : (!"All".equals(bu) ? "bu" : "org");

        List<ActionItem> acts = actions.visible().stream()
                .filter(a -> "All".equals(bu) || bu.equalsIgnoreCase(a.getBuCode()))
                .filter(a -> "All".equals(plant) || plant.equalsIgnoreCase(a.getPlant()))
                .toList();

        return buildOwnershipActionClosure(d, acts, level, bu, plant, upcomingLimit);
    }

    private OwnershipActionClosureDashboardDto buildOwnershipActionClosure(
            List<CalcItem> d,
            List<ActionItem> acts,
            String level,
            String bu,
            String plant,
            Integer upcomingLimit) {
        Set<String> openKeys = acts.stream()
                .filter(a -> !"Closed".equals(a.getStage()))
                .map(ActionItem::getItemKey)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        // 1. Awaiting owner = flagged inventory items without an open action + actions in Prioritized stage (or without person/targetDate)
        long unownedFlaggedItems = d.stream()
                .filter(x -> !x.realFlags().isEmpty() && !openKeys.contains(x.itemKey()))
                .count();
        long prioritizedActions = acts.stream()
                .filter(a -> "Prioritized".equals(a.getStage()))
                .count();
        long awaitingOwner = unownedFlaggedItems + prioritizedActions;

        // 2. Owned, In Action, Overdue/Escalated, Due <=7d, Closed this month, Closure rate
        LocalDate today = LocalDate.now();
        LocalDate firstDayOfMonth = today.withDayOfMonth(1);
        LocalDate firstDayOfNextMonth = firstDayOfMonth.plusMonths(1);

        long ownedCount = 0L;
        long inActionCount = 0L;
        long overdueCount = 0L;
        long due7Count = 0L;
        long closedMtdCount = 0L;
        long totalClosedCount = 0L;
        long totalOpenCount = 0L;

        Map<String, long[]> byFnMap = new TreeMap<>();

        for (ActionItem a : acts) {
            String stage = a.getStage();
            String fn = (a.getFunctionName() != null && !a.getFunctionName().isBlank()) ? a.getFunctionName().trim() : "Unassigned";
            long[] fnCounts = byFnMap.computeIfAbsent(fn, k -> new long[3]); // [open, overdue, closed]

            if ("Closed".equals(stage)) {
                totalClosedCount++;
                fnCounts[2]++;
                LocalDate cd = a.getClosedDate();
                if (cd != null && !cd.isBefore(firstDayOfMonth) && cd.isBefore(firstDayOfNextMonth)) {
                    closedMtdCount++;
                }
            } else {
                totalOpenCount++;
                fnCounts[0]++;
                if ("Owned".equals(stage)) {
                    ownedCount++;
                } else if ("In Action".equals(stage)) {
                    inActionCount++;
                }
                boolean isOverdue = ActionService.overdue(a);
                if (isOverdue) {
                    overdueCount++;
                    fnCounts[1]++;
                } else {
                    Integer dl = ActionService.daysLeft(a);
                    if (dl != null && dl >= 0 && dl <= 7) {
                        due7Count++;
                    }
                }
            }
        }

        long totalActions = acts.size();
        double closureRateExact = totalActions == 0 ? 0.0 : (totalClosedCount * 100.0) / totalActions;
        long closureRateRounded = totalActions == 0 ? 0L : Math.round(closureRateExact);

        OwnershipActionClosureSummaryDto summary = new OwnershipActionClosureSummaryDto(
                awaitingOwner,
                awaitingOwner,
                ownedCount,
                inActionCount,
                overdueCount,
                overdueCount,
                due7Count,
                closedMtdCount,
                closedMtdCount,
                totalClosedCount,
                totalClosedCount,
                totalOpenCount,
                totalOpenCount,
                totalActions,
                closureRateExact,
                closureRateRounded
        );

        // 3. Ownership by Function (empty list when there are no actions)
        List<OwnershipByFunctionDto> ownershipByFunction = new ArrayList<>(byFnMap.size());
        for (Map.Entry<String, long[]> entry : byFnMap.entrySet()) {
            String fnName = entry.getKey();
            long open = entry.getValue()[0];
            long od = entry.getValue()[1];
            long cl = entry.getValue()[2];
            long tot = open + cl;
            // Workload / load = open actions for this function, and loadPercentage = share of total open actions
            long load = open;
            double loadPct = totalOpenCount > 0 ? (open * 100.0) / totalOpenCount : 0.0;
            ownershipByFunction.add(new OwnershipByFunctionDto(
                    fnName,
                    fnName,
                    fnName,
                    open,
                    od,
                    cl,
                    tot,
                    load,
                    loadPct
            ));
        }

        // 4. Upcoming & Overdue Open Actions sorted by targetDate ASC
        List<ActionItem> openActsSorted = acts.stream()
                .filter(a -> !"Closed".equals(a.getStage()))
                .sorted(Comparator.comparing((ActionItem a) -> a.getTargetDate() == null ? LocalDate.MAX : a.getTargetDate())
                        .thenComparing(ActionItem::getId))
                .toList();

        if (upcomingLimit != null && upcomingLimit > 0 && openActsSorted.size() > upcomingLimit) {
            openActsSorted = openActsSorted.subList(0, upcomingLimit);
        }

        List<UpcomingActionDto> upcomingList = new ArrayList<>(openActsSorted.size());
        for (ActionItem a : openActsSorted) {
            Map<String, Object> viewMap = actions.view(a);
            Integer dl = (Integer) viewMap.get("daysLeft");
            boolean isOverdue = Boolean.TRUE.equals(viewMap.get("overdue"));
            String esc = ActionService.escalation(a);
            boolean canUpd = Boolean.TRUE.equals(viewMap.get("canUpdate"));
            boolean canCls = Boolean.TRUE.equals(viewMap.get("canClose"));

            boolean plantHeadEsc = dl != null && dl < -14;
            String escLevel = plantHeadEsc ? "L2_PLANT_HEAD" : (isOverdue ? "L1_FUNCTION_HEAD" : (dl != null && dl <= 7 ? "DUE_WITHIN_7_DAYS" : "ON_TRACK"));
            String statusLabel = plantHeadEsc ? "Escalated" : (isOverdue ? "Overdue" : (dl != null && dl <= 7 ? "Due <7d" : "Due"));

            String fn = a.getFunctionName();
            String person = a.getPerson();
            String ownerDisplay = (fn != null && !fn.isBlank() && person != null && !person.isBlank())
                    ? (fn + " · " + person)
                    : (fn != null && !fn.isBlank() ? fn : (person != null ? person : "Unassigned"));

            upcomingList.add(new UpcomingActionDto(
                    a.getId(),
                    a.getItemKey(),
                    a.getBuCode(),
                    a.getBuCode(),
                    a.getPlant(),
                    a.getCode(),
                    a.getName(),
                    a.getBatch(),
                    a.getMatType(),
                    a.getValueAtRaise(),
                    a.getException(),
                    a.getActionType(),
                    a.getPlan(),
                    a.getPlan(),
                    a.getPriority(),
                    fn,
                    person,
                    ownerDisplay,
                    a.getCreatedDate(),
                    a.getTargetDate(),
                    a.getStage(),
                    a.getRemarks(),
                    dl,
                    isOverdue,
                    plantHeadEsc,
                    escLevel,
                    esc,
                    statusLabel,
                    canUpd,
                    canCls
            ));
        }

        String orgName = settings.get("companyName", "Unichem Laboratories");
        String orgShort = settings.get("companyShort", "Unichem");
        String scopeTitle = !"All".equals(plant) ? plant : (!"All".equals(bu) ? bu + " BU" : orgName);

        return new OwnershipActionClosureDashboardDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                bu,
                plant,
                summary,
                summary,
                ownershipByFunction,
                ownershipByFunction,
                upcomingList,
                upcomingList
        );
    }

    // ---------------- Matrix view ----------------
    public static final Map<String, String> MEASURES = new LinkedHashMap<>();
    static {
        MEASURES.put("value", "Total stock value (₹)"); MEASURES.put("uVal", "Unrestricted value (₹)"); MEASURES.put("qVal", "Quality inspection value (₹)");
        MEASURES.put("bVal", "Blocked value (₹)"); MEASURES.put("aged", "Aged value (₹)"); MEASURES.put("exp", "Expiring value (₹)");
        MEASURES.put("expd", "Expired value (₹)"); MEASURES.put("slow", "Slow / non-moving value (₹)"); MEASURES.put("batches", "Number of batches");
        MEASURES.put("exc", "Exceptions (batches needing action)");
    }

    private ToDoubleFunction<CalcItem> measure(String m, Thresholds t) {
        return switch (m) {
            case "uVal" -> CalcItem::uVal; case "qVal" -> CalcItem::qVal; case "bVal" -> CalcItem::bVal;
            case "aged" -> x -> x.age() != null && x.age() > t.agingDays() ? x.value() : 0;
            case "exp" -> x -> x.rsl() != null && x.rsl() >= 0 && x.rsl() <= t.expiryDays() ? x.value() : 0;
            case "expd" -> x -> x.rsl() != null && x.rsl() < 0 ? x.value() : 0;
            case "slow" -> x -> !"Normal".equals(x.movement()) ? x.value() : 0;
            case "batches" -> x -> 1;
            case "exc" -> x -> x.realFlags().isEmpty() ? 0 : 1;
            default -> CalcItem::value;
        };
    }

    /** Risk share for RAG colouring: share of value (or batches) at risk for the measure. */
    private ToDoubleFunction<CalcItem> riskNum(String m, Thresholds t) {
        return switch (m) {
            case "qVal" -> CalcItem::qVal; case "bVal" -> CalcItem::bVal;
            case "aged", "exp", "expd", "slow" -> measure(m, t);
            case "batches", "exc" -> x -> x.realFlags().isEmpty() ? 0 : 1;
            default -> x -> x.realFlags().isEmpty() ? 0 : x.value();
        };
    }

    @Transactional(readOnly = true)
    public Map<String, Object> matrix(InventoryService.Filter f, String m) {
        Thresholds t = settings.thresholds();
        List<CalcItem> d = inventory.calculated(f);
        ToDoubleFunction<CalcItem> val = measure(m, t), rn = riskNum(m, t);
        ToDoubleFunction<CalcItem> rd = ("batches".equals(m) || "exc".equals(m)) ? x -> 1 : CalcItem::value;
        Set<String> visible = current.visiblePlants();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Plant p : plants.findAllByOrderBySortOrderAscNameAsc()) {
            if (!visible.contains(p.getName())) continue;
            List<CalcItem> pr = d.stream().filter(x -> p.getName().equals(x.plant())).toList();
            Map<String, Object> cells = new LinkedHashMap<>();
            for (String c : MAT_TYPES) {
                List<CalcItem> cr = pr.stream().filter(x -> c.equals(x.matType())).toList();
                cells.put(c, cell(cr, val, rn, rd));
            }
            rows.add(Map.of("plant", p.getName(), "bu", p.getBuCode(), "cells", cells, "total", cell(pr, val, rn, rd)));
        }
        Map<String, Object> colTotals = new LinkedHashMap<>();
        for (String c : MAT_TYPES) colTotals.put(c, cell(d.stream().filter(x -> c.equals(x.matType())).toList(), val, rn, rd));
        return Map.of("measure", m, "measureLabel", MEASURES.getOrDefault(m, m), "measures", MEASURES, "columns", MAT_TYPES,
                "rows", rows, "columnTotals", colTotals, "grand", cell(d, val, rn, rd));
    }

    private Map<String, Object> cell(List<CalcItem> l, ToDoubleFunction<CalcItem> val, ToDoubleFunction<CalcItem> rn, ToDoubleFunction<CalcItem> rd) {
        double n = sum(l, rn), den = sum(l, rd);
        Map<String, Object> m = new HashMap<>();
        m.put("v", sum(l, val)); m.put("share", den == 0 ? null : n / den);
        return m;
    }

    public static <K> Map<K, Double> groupSum(List<CalcItem> l, Function<CalcItem, K> k) {
        return l.stream().collect(Collectors.groupingBy(k, LinkedHashMap::new, Collectors.summingDouble(CalcItem::value)));
    }

    // ---------------- Business Unit-wise Comparison API ----------------

    /**
     * Dynamic Business Unit-wise Comparison endpoint reusing the exact same stock-status,
     * aging, expiry, consumables, exception, and action-pipeline rules as the dashboard.
     */
    @Transactional(readOnly = true)
    public BusinessUnitComparisonResponseDto businessUnitComparison(InventoryService.Filter f, Long businessUnitId) {
        String resolvedBu = inventory.resolveBu(f != null ? f.bu() : null, businessUnitId);
        InventoryService.Filter effectiveFilter = (f == null)
                ? new InventoryService.Filter(resolvedBu, null, null, null, null, null, null, null, null, null)
                : new InventoryService.Filter(resolvedBu, f.plant(), f.cat(), f.status(), f.dept(), f.loc(), f.q(), f.minValue(), f.from(), f.to());

        Thresholds t = settings.thresholds();
        List<CalcItem> d = inventory.calculated(effectiveFilter);

        String bu = InventoryService.Filter.all(effectiveFilter.bu()) ? "All" : effectiveFilter.bu().trim();
        String plant = InventoryService.Filter.all(effectiveFilter.plant()) ? "All" : effectiveFilter.plant().trim();

        List<ActionItem> acts = actions.visible().stream()
                .filter(a -> "All".equals(bu) || bu.equalsIgnoreCase(a.getBuCode()))
                .filter(a -> "All".equals(plant) || plant.equalsIgnoreCase(a.getPlant()))
                .toList();

        Set<String> visible = current.visiblePlants();
        List<Plant> plantList = plants.findAllByOrderBySortOrderAscNameAsc().stream()
                .filter(p -> visible.contains(p.getName()))
                .toList();
        List<BusinessUnit> activeBus = bus.findByActiveTrueOrderByOrderAsc();
        Map<String, BusinessUnit> buByCode = new LinkedHashMap<>();
        for (BusinessUnit b : activeBus) {
            if (b.isActive()) buByCode.put(b.getCode(), b);
        }
        Map<String, Object> totalsMap = agg(d, t);

        return buildBusinessUnitComparison(d, acts, plantList, buByCode, totalsMap, effectiveFilter, businessUnitId, t);
    }

    private BusinessUnitComparisonResponseDto buildBusinessUnitComparison(
            List<CalcItem> d,
            List<ActionItem> acts,
            List<Plant> plantList,
            Map<String, BusinessUnit> buByCode,
            Map<String, Object> totalsMap,
            InventoryService.Filter f,
            Long businessUnitId,
            Thresholds t) {
        String bu = (f == null || InventoryService.Filter.all(f.bu())) ? "All" : f.bu().trim();
        String plant = (f == null || InventoryService.Filter.all(f.plant())) ? "All" : f.plant().trim();
        String level = !"All".equals(plant) ? "unit" : (!"All".equals(bu) ? "bu" : "org");

        List<String> buCodes = new ArrayList<>();
        if ("All".equals(bu)) {
            buCodes.addAll(buByCode.keySet());
            plantList.stream().map(Plant::getBuCode).filter(Objects::nonNull).distinct().forEach(b -> {
                if (!buCodes.contains(b)) buCodes.add(b);
            });
            d.stream().map(CalcItem::bu).filter(Objects::nonNull).distinct().forEach(b -> {
                if (!buCodes.contains(b)) buCodes.add(b);
            });
        } else {
            buCodes.add(bu);
        }

        double grandTotalValue = ((Number) totalsMap.get("v")).doubleValue();
        List<BusinessUnitComparisonRowDto> rows = new ArrayList<>(buCodes.size());

        for (String buCode : buCodes) {
            BusinessUnit bm = buByCode.get(buCode);
            if (bm == null) {
                for (BusinessUnit candidate : bus.findAll()) {
                    if (buCode.equalsIgnoreCase(candidate.getCode())) {
                        bm = candidate;
                        break;
                    }
                }
            }
            Long buId = bm != null ? bm.getId() : null;
            String buName = (bm != null && bm.getName() != null && !bm.getName().isBlank()) ? bm.getName() : buCode;

            List<CalcItem> buItems = d.stream()
                    .filter(x -> buCode.equalsIgnoreCase(x.bu()))
                    .toList();
            List<ActionItem> buActs = acts.stream()
                    .filter(a -> buCode.equalsIgnoreCase(a.getBuCode()))
                    .toList();

            int unitsCount = (int) plantList.stream()
                    .filter(p -> buCode.equalsIgnoreCase(p.getBuCode()))
                    .count();
            if (unitsCount == 0) {
                unitsCount = (int) buItems.stream().map(CalcItem::plant).filter(Objects::nonNull).distinct().count();
            }

            Map<String, Object> m = agg(buItems, t);
            long batches = ((Number) m.get("batchCount")).longValue();
            double totalValue = ((Number) m.get("v")).doubleValue();
            double share = grandTotalValue > 0 ? (totalValue * 100.0) / grandTotalValue : 0.0;
            double uVal = ((Number) m.get("u")).doubleValue();
            double qVal = ((Number) m.get("q")).doubleValue();
            double bVal = ((Number) m.get("b")).doubleValue();
            double agedVal = ((Number) m.get("aged")).doubleValue();
            double expVal = ((Number) m.get("exp")).doubleValue();
            double expdVal = ((Number) m.get("expd")).doubleValue();
            double consVal = ((Number) m.get("cons")).doubleValue();
            long exc = ((Number) m.get("exc")).longValue();
            long openActs = buActs.stream().filter(a -> !"Closed".equals(a.getStage())).count();
            long overdueActs = buActs.stream().filter(ActionService::overdue).count();

            rows.add(new BusinessUnitComparisonRowDto(
                    buId,
                    buCode,
                    buName,
                    buCode,
                    unitsCount,
                    batches,
                    batches,
                    totalValue,
                    totalValue,
                    share,
                    uVal,
                    uVal,
                    qVal,
                    qVal,
                    bVal,
                    bVal,
                    agedVal,
                    agedVal,
                    expVal,
                    expVal,
                    expdVal,
                    expdVal,
                    consVal,
                    consVal,
                    exc,
                    exc,
                    openActs,
                    openActs,
                    overdueActs,
                    overdueActs,
                    openActs + " / " + overdueActs
            ));
        }

        String orgName = settings.get("companyName", "Unichem Laboratories Ltd.");
        String orgShort = settings.get("companyShort", "Unichem");
        String scopeTitle = !"All".equals(plant) ? plant : (!"All".equals(bu) ? bu + " BU" : orgName);

        long totalBatches = ((Number) totalsMap.get("batchCount")).longValue();
        double totalU = ((Number) totalsMap.get("u")).doubleValue();
        double totalQ = ((Number) totalsMap.get("q")).doubleValue();
        double totalB = ((Number) totalsMap.get("b")).doubleValue();
        double totalAged = ((Number) totalsMap.get("aged")).doubleValue();
        double totalExp = ((Number) totalsMap.get("exp")).doubleValue();
        double totalExpd = ((Number) totalsMap.get("expd")).doubleValue();
        double totalCons = ((Number) totalsMap.get("cons")).doubleValue();
        long totalExc = ((Number) totalsMap.get("exc")).longValue();
        long totalOpenActs = acts.stream().filter(a -> !"Closed".equals(a.getStage())).count();
        long totalOverdueActs = acts.stream().filter(ActionService::overdue).count();

        BusinessUnitComparisonRowDto totalRow = new BusinessUnitComparisonRowDto(
                null,
                "TOTAL",
                "Total — " + scopeTitle,
                "TOTAL",
                plantList.size(),
                totalBatches,
                totalBatches,
                grandTotalValue,
                grandTotalValue,
                grandTotalValue > 0 ? 100.0 : 0.0,
                totalU,
                totalU,
                totalQ,
                totalQ,
                totalB,
                totalB,
                totalAged,
                totalAged,
                totalExp,
                totalExp,
                totalExpd,
                totalExpd,
                totalCons,
                totalCons,
                totalExc,
                totalExc,
                totalOpenActs,
                totalOpenActs,
                totalOverdueActs,
                totalOverdueActs,
                totalOpenActs + " / " + totalOverdueActs
        );

        return new BusinessUnitComparisonResponseDto(
                orgName,
                orgShort,
                scopeTitle,
                level,
                bu,
                businessUnitId,
                plant,
                t,
                rows,
                rows,
                totalRow,
                totalRow
        );
    }
}
