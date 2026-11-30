package com.unichem.inventory.service;

import com.unichem.inventory.domain.ActionItem;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.AgingDetailItemDto;
import com.unichem.inventory.dto.Dtos.ConsumableItemDto;
import com.unichem.inventory.dto.Dtos.ExpiryMonitoringItemDto;
import com.unichem.inventory.dto.Thresholds;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

import static com.unichem.inventory.domain.Constants.*;

/** Excel & CSV exports: inventory register with calculated fields, management report, action register, templates. */
@Service
@RequiredArgsConstructor
public class ExportService {
    private final InventoryService inventory;
    private final ActionService actions;
    private final AnalyticsService analytics;
    private final SettingsService settings;
    private final AuditService audit;

    private static final DateTimeFormatter CSV_DATE_FMT = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private static final String[] INV_HEAD = {"BU", "Plant", "Category", "Department", "Sub-category", "Code", "Description", "Batch", "UOM", "Storage Loc",
            "Unrestricted Qty", "Quality Qty", "Blocked Qty", "Total Qty", "Unit Cost", "Total Value", "Unrestricted Value", "Quality Value", "Blocked Value",
            "GR Posting Date", "Lying Since", "Inventory Age (d)", "Aging Bucket", "Date of Manufacture", "SLED/BBD", "Date Type", "Remaining Shelf Life (d)",
            "Expiry Band", "Last Posting Date", "Days Since Issue", "Movement", "Stock Status", "Consumable Status", "Exceptions", "Priority", "Score"};

    private List<Object> invRow(CalcItem x, Thresholds t) {
        return Arrays.asList(x.bu(), x.plant(), x.matType(), x.dept(), x.subCat(), x.code(), x.name(), x.batch(), x.uom(), x.storageLoc(),
                x.unrestrictedQty(), x.qualityQty(), x.blockedQty(), x.qty(), x.unitCost(), Math.round(x.value()), Math.round(x.uVal()), Math.round(x.qVal()),
                Math.round(x.bVal()), x.receiptDate(), x.lying(), x.age(), x.bucket(), x.mfgDate(), x.expiryDate(), x.dateType(), x.rsl(), x.band(),
                x.lastIssueDate(), x.dsi(), x.movement(), String.join("/", x.statuses()), x.consStatus(),
                x.flags().stream().map(f -> CalcService.flagLabel(f, t)).collect(Collectors.joining("; ")), x.prio(), x.score());
    }

    private static final String[] ACT_HEAD = {"ID", "Priority", "Stage", "BU", "Plant", "Category", "Code", "Description", "Batch", "Exception", "Action Type",
            "Action Plan", "Responsible Function", "Responsible Person", "Created", "Target Date", "Days Left", "Escalation", "Closed Date", "Closure", "Remarks"};

    private static final String[] ACTIONS_CSV_HEAD = {
            "Priority", "Score", "Exception", "Material", "Code", "Category", "Plant", "Batch", "Value",
            "Age", "Shelf life", "Suggested owner", "Assigned owner", "Action", "Target date", "Status"
    };

    private static final String[] ACTIONS_CLOSED_CSV_HEAD = {
            "ID", "Priority", "Material", "Batch", "Exception", "Action Type", "Action Plan",
            "Function", "Person", "Target Date", "Closed Date", "Days Left", "Escalation", "Stage", "Closure Remarks"
    };

    private List<Object> actionCsvRow(ActionItem a) {
        String status = a.getStatus();
        if (status == null || status.isBlank()) {
            status = "Closed".equalsIgnoreCase(a.getStage()) ? "CLOSED" : "OPEN";
        }
        return Arrays.asList(
                a.getPriority(),
                a.getRiskScore() != null ? a.getRiskScore() : 0,
                a.getException() != null ? a.getException() : "",
                a.getName() != null ? a.getName() : "",
                a.getCode() != null ? a.getCode() : "",
                a.getMatType() != null ? a.getMatType() : "",
                a.getPlant() != null ? a.getPlant() : "",
                a.getBatch() != null ? a.getBatch() : "",
                a.getValueAtRaise() != null ? Math.round(a.getValueAtRaise().doubleValue() * 100.0) / 100.0 : 0.0,
                a.getAgeDays() != null ? a.getAgeDays() : "",
                a.getShelfLifeDays() != null ? a.getShelfLifeDays() : "",
                a.getFunctionName() != null ? a.getFunctionName() : "",
                a.getPerson() != null ? a.getPerson() : "",
                a.getPlan() != null ? a.getPlan() : "",
                a.getTargetDate(),
                status
        );
    }

    private List<Object> actionClosedCsvRow(ActionItem a) {
        Integer dl = ActionService.daysLeft(a);
        String esc = ActionService.escalation(a);
        return Arrays.asList(
                a.getId() != null ? a.getId() : "",
                a.getPriority() != null ? a.getPriority() : "",
                a.getName() != null ? a.getName() : "",
                a.getBatch() != null ? a.getBatch() : "",
                a.getException() != null ? a.getException() : "",
                a.getActionType() != null ? a.getActionType() : "",
                a.getActionPlan() != null ? a.getActionPlan() : (a.getPlan() != null ? a.getPlan() : ""),
                a.getFunction() != null ? a.getFunction() : (a.getFunctionName() != null ? a.getFunctionName() : ""),
                a.getPerson() != null ? a.getPerson() : "",
                a.getTargetDate(),
                a.getClosedDate(),
                dl != null ? dl : "",
                esc != null ? esc : "",
                a.getStage() != null ? a.getStage() : "",
                a.getClosureRemarks() != null ? a.getClosureRemarks() : (a.getRemarks() != null ? a.getRemarks() : "")
        );
    }

    private List<Object> actRow(ActionItem a) {
        return Arrays.asList(a.getId(), a.getPriority(), a.getStage(), a.getBuCode(), a.getPlant(), a.getMatType(), a.getCode(), a.getName(), a.getBatch(),
                a.getException(), a.getActionType(), a.getPlan(), a.getFunctionName(), a.getPerson(), a.getCreatedDate(), a.getTargetDate(),
                ActionService.daysLeft(a), ActionService.escalation(a), a.getClosedDate(), a.getClosure(), a.getRemarks());
    }

    private static final String[] AGING_HEAD = {
            "BU", "Plant", "Description", "Code", "Category", "Department", "Sub-category", "Storage Loc", "Batch/Lot", "UOM",
            "Quantity", "Unrestricted Qty", "Quality Qty", "Blocked Qty", "Unit Cost", "Value", "Stock Status",
            "Lying Since", "Age (d)", "Bucket", "Priority", "Responsible Function", "Required Action", "Action ID", "Action Stage"
    };

    private List<Object> agingRow(AgingDetailItemDto x) {
        return Arrays.asList(
                x.bu(), x.plant(), x.description(), x.code(), x.category(), x.dept(), x.subCat(), x.storageLoc(), x.batch(), x.uom(),
                x.quantity(), x.unrestrictedQty(), x.qualityQty(), x.blockedQty(), x.unitCost(), Math.round(x.value()), x.stockStatus(),
                x.lying(), x.age(), x.bucket(), x.priority(), x.responsibleFunction(), x.requiredAction(), x.actionId(), x.actionStage()
        );
    }

    private static final String[] EXPIRY_HEAD = {
            "BU", "Plant", "Material Description", "Material Code", "Category", "Department", "Sub-category", "Storage Loc", "Batch/Lot", "UOM",
            "Quantity", "Unrestricted Qty", "Quality Qty", "Blocked Qty", "Unit Cost", "Value", "MFG Date",
            "Monitoring Date (SLED/BBD)", "Monitoring Date Type", "Remaining Days", "Shelf-Life Band", "Stock Status",
            "Action Plan", "Responsible", "Target Completion", "Action ID", "Action Stage"
    };

    private List<Object> expiryRow(ExpiryMonitoringItemDto x) {
        return Arrays.asList(
                x.bu(), x.plant(), x.materialDescription(), x.materialCode(), x.category(), x.dept(), x.subCat(), x.storageLoc(), x.batch(), x.uom(),
                x.quantity(), x.unrestrictedQty(), x.qualityQty(), x.blockedQty(), x.unitCost(), Math.round(x.value()), x.mfgDate(),
                x.monitoringDate(), x.monitoringDateType(), x.remainingDays(), x.shelfLifeBand(), x.stockStatus(),
                x.actionPlan() != null ? x.actionPlan() : "",
                x.responsible() != null ? x.responsible() : "",
                x.targetCompletion(),
                x.actionId() != null ? x.actionId() : "",
                x.actionStage() != null ? x.actionStage() : ""
        );
    }

    private static final String[] CONS_HEAD = {
            "BU", "Plant", "Item Description", "Material Code", "Department", "Sub-category", "Storage Loc", "Batch/Lot", "UOM",
            "Current Stock", "Unrestricted Qty", "Quality Qty", "Blocked Qty", "Unit Cost", "Stock Value", "ABC Class",
            "Receipt / GRN Date", "Lying Since", "Inventory Age (d)", "Last Issue Date", "Days Since Issue", "Status",
            "Stock Status", "Action / Remarks", "Responsible", "Target Date", "Action ID", "Action Stage"
    };

    private List<Object> consRow(ConsumableItemDto x) {
        return Arrays.asList(
                x.bu(), x.plant(), x.itemDescription(), x.materialCode(), x.department(), x.subCategory(), x.storageLoc(), x.batch(), x.uom(),
                x.currentStock(), x.unrestrictedQty(), x.qualityQty(), x.blockedQty(), x.unitCost(), Math.round(x.stockValue()), x.abcClass(),
                x.receiptGrnDate(), x.lyingSince(), x.inventoryAge(), x.lastIssueDate(), x.daysSinceIssue(), x.status(),
                x.stockStatus(),
                x.action() != null ? x.action() : "",
                x.responsible() != null ? x.responsible() : "",
                x.targetDate(),
                x.actionId() != null ? x.actionId() : "",
                x.actionStage() != null ? x.actionStage() : ""
        );
    }

    public byte[] inventory(InventoryService.Filter f) {
        Thresholds t = settings.thresholds();
        List<CalcItem> d = inventory.calculated(f);
        audit.log("Exported inventory", d.size() + " records");
        return book(Map.of("Inventory", sheet(INV_HEAD, d.stream().map(x -> invRow(x, t)).toList())));
    }

    public byte[] inventory(InventoryService.Filter f, String lens, String bucket, Boolean defaultOver180) {
        return inventory(f, lens, bucket, defaultOver180, null, null);
    }

    public byte[] inventory(InventoryService.Filter f, String lens, String bucket, Boolean defaultOver180, String band, Boolean expiryScope) {
        return inventory(f, lens, bucket, defaultOver180, band, expiryScope, null, null, null, null, null, null);
    }

    public byte[] inventory(
            InventoryService.Filter f,
            String lens,
            String bucket,
            Boolean defaultOver180,
            String band,
            Boolean expiryScope,
            String cs,
            String vb,
            Double minvThousand,
            String abc,
            String top,
            String sort) {
        boolean isConsExport = (cs != null && !cs.isBlank())
                || (vb != null && !vb.isBlank())
                || (minvThousand != null && minvThousand > 0)
                || (abc != null && !abc.isBlank())
                || (top != null && !top.isBlank())
                || (sort != null && !sort.isBlank() && "Consumable".equalsIgnoreCase(f != null ? f.cat() : null));
        if (isConsExport) {
            List<ConsumableItemDto> rows = inventory.consumableItems(f, f != null ? f.dept() : null, cs, vb, minvThousand, abc, top, sort);
            audit.log("Exported consumables", rows.size() + " records");
            return book(Map.of("Consumables", sheet(CONS_HEAD, rows.stream().map(this::consRow).toList())));
        }
        if ((band != null && !band.isBlank()) || Boolean.TRUE.equals(expiryScope)) {
            List<ExpiryMonitoringItemDto> rows = inventory.expiryMonitoringItems(f, band);
            audit.log("Exported expiry monitoring", rows.size() + " records");
            return book(Map.of("Expiry Monitoring", sheet(EXPIRY_HEAD, rows.stream().map(this::expiryRow).toList())));
        }
        if ((lens != null && !lens.isBlank() && !"All".equalsIgnoreCase(lens))
                || (bucket != null && !bucket.isBlank() && !"All".equalsIgnoreCase(bucket))
                || Boolean.TRUE.equals(defaultOver180)) {
            List<AgingDetailItemDto> rows = inventory.agingDetailItems(f, lens, bucket, Boolean.TRUE.equals(defaultOver180));
            audit.log("Exported aged inventory", rows.size() + " records");
            return book(Map.of("Aged Inventory", sheet(AGING_HEAD, rows.stream().map(this::agingRow).toList())));
        }
        return inventory(f);
    }

    public byte[] inventoryCsv(InventoryService.Filter f) {
        Thresholds t = settings.thresholds();
        List<CalcItem> d = inventory.calculated(f);
        audit.log("Exported inventory (CSV)", d.size() + " records");
        return csv(INV_HEAD, d.stream().map(x -> invRow(x, t)).toList());
    }

    public byte[] inventoryCsv(InventoryService.Filter f, String lens, String bucket, Boolean defaultOver180) {
        return inventoryCsv(f, lens, bucket, defaultOver180, null, null);
    }

    public byte[] inventoryCsv(InventoryService.Filter f, String lens, String bucket, Boolean defaultOver180, String band, Boolean expiryScope) {
        return inventoryCsv(f, lens, bucket, defaultOver180, band, expiryScope, null, null, null, null, null, null);
    }

    public byte[] inventoryCsv(
            InventoryService.Filter f,
            String lens,
            String bucket,
            Boolean defaultOver180,
            String band,
            Boolean expiryScope,
            String cs,
            String vb,
            Double minvThousand,
            String abc,
            String top,
            String sort) {
        boolean isConsExport = (cs != null && !cs.isBlank())
                || (vb != null && !vb.isBlank())
                || (minvThousand != null && minvThousand > 0)
                || (abc != null && !abc.isBlank())
                || (top != null && !top.isBlank())
                || ("Consumable".equalsIgnoreCase(f != null ? f.cat() : null));
        if (isConsExport) {
            return consumablesCsv(f, f != null ? f.dept() : null, cs, vb, minvThousand, abc, top, sort);
        }
        if ((band != null && !band.isBlank()) || Boolean.TRUE.equals(expiryScope)) {
            return expiryCsv(f, band);
        }
        if ((lens != null && !lens.isBlank() && !"All".equalsIgnoreCase(lens))
                || (bucket != null && !bucket.isBlank() && !"All".equalsIgnoreCase(bucket))
                || Boolean.TRUE.equals(defaultOver180)) {
            return agingCsv(f, lens, bucket, Boolean.TRUE.equals(defaultOver180));
        }
        return inventoryCsv(f);
    }

    public byte[] agingCsv(InventoryService.Filter f, String lens, String bucket, boolean defaultOver180) {
        List<AgingDetailItemDto> rows = inventory.agingDetailItems(f, lens, bucket, defaultOver180);
        audit.log("Exported aged inventory (CSV)", rows.size() + " records");
        return csv(AGING_HEAD, rows.stream().map(this::agingRow).toList());
    }

    public byte[] expiryCsv(InventoryService.Filter f, String band) {
        List<ExpiryMonitoringItemDto> rows = inventory.expiryMonitoringItems(f, band);
        audit.log("Exported expiry monitoring (CSV)", rows.size() + " records");
        return csv(EXPIRY_HEAD, rows.stream().map(this::expiryRow).toList());
    }

    public byte[] consumablesCsv(
            InventoryService.Filter f,
            String itemDept,
            String cs,
            String vb,
            Double minvThousand,
            String abc,
            String top,
            String sort) {
        List<ConsumableItemDto> rows = inventory.consumableItems(f, itemDept, cs, vb, minvThousand, abc, top, sort);
        audit.log("Exported consumables (CSV)", rows.size() + " records");
        return csv(CONS_HEAD, rows.stream().map(this::consRow).toList());
    }

    private static byte[] csv(String[] head, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF'); // UTF-8 BOM for Excel compatibility
        appendCsvLine(sb, Arrays.asList((Object[]) head));
        for (List<Object> row : rows) {
            appendCsvLine(sb, row);
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void appendCsvLine(StringBuilder sb, List<Object> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) sb.append(',');
            Object v = cells.get(i);
            String s;
            if (v == null) {
                s = "";
            } else if (v instanceof LocalDate ld) {
                s = ld.format(CSV_DATE_FMT);
            } else {
                s = v.toString();
            }
            if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
                sb.append('"').append(s.replace("\"", "\"\"")).append('"');
            } else {
                sb.append(s);
            }
        }
        sb.append("\r\n");
    }

    public byte[] actions() {
        List<ActionItem> l = actions.visible();
        audit.log("Exported", "Action register · " + l.size());
        return book(Map.of("Actions", sheet(ACT_HEAD, l.stream().map(this::actRow).toList())));
    }

    public byte[] actionsCsv(List<ActionItem> list) {
        audit.log("Exported actions (CSV)", list.size() + " records");
        return csv(ACTIONS_CSV_HEAD, list.stream().map(this::actionCsvRow).toList());
    }

    public byte[] actionsClosedCsv(List<ActionItem> list) {
        audit.log("Exported closed actions (CSV)", list.size() + " records");
        return csv(ACTIONS_CLOSED_CSV_HEAD, list.stream().map(this::actionClosedCsvRow).toList());
    }

    @SuppressWarnings("unchecked")
    public byte[] report(InventoryService.Filter f) {
        Thresholds t = settings.thresholds();
        List<CalcItem> d = inventory.calculated(f);
        Map<String, Object> a = analytics.agg(d, t);
        List<List<Object>> sum = new ArrayList<>();
        sum.add(List.of("Unichem Inventory Management — Management Report"));
        sum.add(List.of("Generated", LocalDate.now().toString()));
        sum.add(List.of()); sum.add(List.of("KPI", "Value (₹)", "Count"));
        sum.add(List.of("Total inventory value", Math.round((double) a.get("v")), a.get("n")));
        sum.add(List.of("Unrestricted", Math.round((double) a.get("u")), ""));
        sum.add(List.of("Quality", Math.round((double) a.get("q")), ""));
        sum.add(List.of("Blocked", Math.round((double) a.get("b")), ""));
        sum.add(List.of("Aged >" + t.agingDays() + " days", Math.round((double) a.get("aged")), a.get("agedN")));
        sum.add(List.of("Expiry ≤" + t.expiryDays() + " days", Math.round((double) a.get("exp")), a.get("expN")));
        sum.add(List.of("Expired", Math.round((double) a.get("expd")), a.get("expdN")));
        sum.add(List.of("Consumables", Math.round((double) a.get("cons")), a.get("consN")));
        sum.add(List.of()); sum.add(List.of("Category", "Unrestricted", "Quality", "Blocked", "Total"));
        for (String c : MAT_TYPES) {
            List<CalcItem> r = d.stream().filter(x -> c.equals(x.matType())).toList();
            sum.add(List.of(c, Math.round(AnalyticsService.sum(r, CalcItem::uVal)), Math.round(AnalyticsService.sum(r, CalcItem::qVal)),
                    Math.round(AnalyticsService.sum(r, CalcItem::bVal)), Math.round(AnalyticsService.sum(r, CalcItem::value))));
        }
        Map<String, List<List<Object>>> sheets = new LinkedHashMap<>();
        sheets.put("Summary", sum);
        sheets.put("Inventory", sheet(INV_HEAD, d.stream().map(x -> invRow(x, t)).toList()));
        sheets.put("Expiry le " + t.expiryDays() + "d", sheet(INV_HEAD, d.stream().filter(x -> x.rsl() != null && x.rsl() <= t.expiryDays()).sorted(Comparator.comparing(CalcItem::rsl)).map(x -> invRow(x, t)).toList()));
        sheets.put("Aged gt " + t.agingDays() + "d", sheet(INV_HEAD, d.stream().filter(x -> x.age() != null && x.age() > t.agingDays()).sorted(Comparator.comparing(CalcItem::age).reversed()).map(x -> invRow(x, t)).toList()));
        sheets.put("Consumables", sheet(INV_HEAD, d.stream().filter(x -> "Consumable".equals(x.matType())).map(x -> invRow(x, t)).toList()));
        sheets.put("Exceptions", sheet(INV_HEAD, d.stream().filter(x -> !x.realFlags().isEmpty()).sorted(Comparator.comparingInt(CalcItem::score).reversed()).map(x -> invRow(x, t)).toList()));
        sheets.put("Actions", sheet(ACT_HEAD, actions.visible().stream().map(this::actRow).toList()));
        audit.log("Exported", "Management report (Excel)");
        return book(sheets);
    }

    public byte[] template(String kind) {
        List<String> head = "sap".equals(kind) ? ImportService.SAP_COLUMNS : ImportService.APP_COLUMNS;
        List<List<Object>> rows = new ArrayList<>();
        rows.add(new ArrayList<>(head));
        rows.add(templateSampleRow(kind));
        return book(Map.of("sap".equals(kind) ? "SAP Stock" : "Inventory", rows));
    }

    public byte[] templateCsv(String kind) {
        List<String> head = "sap".equals(kind) ? ImportService.SAP_COLUMNS : ImportService.APP_COLUMNS;
        return csv(head.toArray(String[]::new), List.of(templateSampleRow(kind)));
    }

    private static List<Object> templateSampleRow(String kind) {
        if ("sap".equals(kind)) return Arrays.asList("110034501", "Lactose monohydrate IP", "1200", "RM01", "ZRAW", "R007", "KG", "RM25A0141", 1200, 252000,
                0, 0, 0, 0, 0, 0, 0, 0, "12.01.2025", "11.01.2027", "05.02.2025", "14.10.2026");
        return Arrays.asList("Formulation", "GOA-1", "ZRAW", "", "", "RM-1102-0045", "Lactose monohydrate IP", "B2201", "KG", "RM01", 1200, 0, 0, 210,
                "01.08.2026", "", "10.07.2026", "09.07.2028", "Retest", "", "", "");
    }

    private static List<List<Object>> sheet(String[] head, List<List<Object>> rows) {
        List<List<Object>> out = new ArrayList<>();
        out.add(Arrays.asList((Object[]) head));
        out.addAll(rows);
        return out;
    }

    private static byte[] book(Map<String, List<List<Object>>> sheets) {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            CellStyle hs = wb.createCellStyle(); Font hf = wb.createFont(); hf.setBold(true); hs.setFont(hf);
            hs.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex()); hs.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle ds = wb.createCellStyle(); ds.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("dd.mm.yyyy"));
            for (var e : sheets.entrySet()) {
                Sheet sh = wb.createSheet(e.getKey().length() > 31 ? e.getKey().substring(0, 31) : e.getKey());
                int r = 0;
                for (List<Object> row : e.getValue()) {
                    Row xr = sh.createRow(r);
                    for (int c = 0; c < row.size(); c++) {
                        Object v = row.get(c); Cell cell = xr.createCell(c);
                        if (v instanceof Number n) cell.setCellValue(n.doubleValue());
                        else if (v instanceof LocalDate d) { cell.setCellValue(d); cell.setCellStyle(ds); }
                        else if (v != null) cell.setCellValue(v.toString());
                        if (r == 0 && !"Summary".equals(e.getKey())) cell.setCellStyle(hs);
                    }
                    r++;
                }
                if (!"Summary".equals(e.getKey())) sh.createFreezePane(0, 1);
                int cols = e.getValue().isEmpty() ? 0 : e.getValue().get(0).size();
                for (int c = 0; c < cols; c++) sh.setColumnWidth(c, 18 * 256);
            }
            wb.write(bos);
            return bos.toByteArray();
        } catch (Exception ex) { throw new IllegalStateException("Could not build Excel file: " + ex.getMessage(), ex); }
    }
}
