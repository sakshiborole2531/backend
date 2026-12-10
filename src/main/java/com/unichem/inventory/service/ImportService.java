package com.unichem.inventory.service;

import com.unichem.inventory.domain.*;
import com.unichem.inventory.dto.CalcItem;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import com.unichem.inventory.dto.Dtos.ImportResult;
import com.unichem.inventory.dto.Dtos.ImportRow;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.ActionItemRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import com.unichem.inventory.repo.SyncLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.util.XMLHelper;
import org.apache.poi.xssf.eventusermodel.ReadOnlySharedStringsTable;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.ContentHandler;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static com.unichem.inventory.domain.Constants.*;

/** Inventory import from the Unichem SAP stock report (22 columns) or the app template: preview → validate → commit. */
@Service
@RequiredArgsConstructor
@Slf4j
public class ImportService {
    public static final int IMPORT_TIMEOUT_SECONDS = 120;
    private static final int IMPORT_CHUNK_SIZE = 1000;

    @PersistenceContext
    private EntityManager entityManager;

    private final InventoryItemRepository repo;
    private final ActionItemRepository actions;
    private final SyncLogRepository syncLog;
    private final MasterLookup lookup;
    private final CurrentUserService current;
    private final CalcService calc;
    private final SettingsService settings;
    private final SnapshotService snapshots;
    private final AuditService audit;
    private final DataQualityService dataQuality;

    /** field → accepted header names. */
    static final Map<String, List<String>> SAPSTOCK = new LinkedHashMap<>();
    static final Map<String, List<String>> SAPSTOCK_SUM = new LinkedHashMap<>();
    static final Map<String, List<String>> APP = new LinkedHashMap<>();
    public static final List<String> SAP_COLUMNS = List.of("Material", "Material Description", "Plant", "Storage Location", "Material Type", "Material Group",
            "Base Unit of Measure", "Batch", "Unrestricted", "Unrestricted Stock Value", "In Quality Insp.", "Quality Inspection Value", "Restricted-Use Stock",
            "Restricted Stock Value", "Stock in transfer", "Stock In Transfer Value", "Blocked", "Blocked Stock Value", "Date of Manufacture", "SLED/BBD",
            "GR Posting Date", "Last Posting Date");
    public static final List<String> APP_COLUMNS = List.of("Business Unit", "Plant", "Material Category", "Department", "Sub-category", "Material Code",
            "Material Description", "Batch / Lot", "UOM", "Storage Location", "Unrestricted Qty", "Quality Inspection Qty", "Blocked Qty", "Unit Cost (INR)",
            "GR Posting Date", "Lying Since", "Date of Manufacture", "SLED/BBD", "Date Type", "Last Posting Date", "Block Reason", "Remarks");
    static {
        SAPSTOCK.put("code", List.of("Material")); SAPSTOCK.put("name", List.of("Material Description")); SAPSTOCK.put("plant", List.of("Plant", "Name 1"));
        SAPSTOCK.put("storageLoc", List.of("Storage Location")); SAPSTOCK.put("matType", List.of("Material Type")); SAPSTOCK.put("matGroup", List.of("Material Group"));
        SAPSTOCK.put("uom", List.of("Base Unit of Measure")); SAPSTOCK.put("batch", List.of("Batch")); SAPSTOCK.put("unrestrictedQty", List.of("Unrestricted"));
        SAPSTOCK.put("qualityQty", List.of("In Quality Insp.")); SAPSTOCK.put("mfgDate", List.of("Date of Manufacture", "Manufacture Date"));
        SAPSTOCK.put("expiryDate", List.of("SLED/BBD", "SLED / BBD", "Shelf Life Expiry Date")); SAPSTOCK.put("receiptDate", List.of("GR Posting Date", "GR Date", "Creation Date"));
        SAPSTOCK.put("lastIssueDate", List.of("Last Posting Date", "Last Goods Issue Date"));
        SAPSTOCK_SUM.put("blockedQty", List.of("Blocked", "Restricted-Use Stock", "Returns", "Valuated Goods Receipt Blocked Stock"));
        SAPSTOCK_SUM.put("totalValue", List.of("Unrestricted Stock Value", "Quality Inspection Value", "Blocked Stock Value", "Restricted Stock Value",
                "Value Unrestricted", "Value in QualInsp.", "Value BlockedStock", "Value Restricted"));
        SAPSTOCK_SUM.put("transitQty", List.of("Stock in transfer", "Stock in Transit", "Transit and Transfer"));
        SAPSTOCK_SUM.put("transitValue", List.of("Stock In Transfer Value", "Value in Transit", "Val. in Trans./Tfr"));
        String[][] app = {{"bu", "Business Unit"}, {"plant", "Plant"}, {"matType", "Material Category"}, {"dept", "Department"}, {"subCat", "Sub-category"},
                {"code", "Material Code"}, {"name", "Material Description"}, {"batch", "Batch / Lot"}, {"uom", "UOM"}, {"storageLoc", "Storage Location"},
                {"unrestrictedQty", "Unrestricted Qty"}, {"qualityQty", "Quality Inspection Qty"}, {"blockedQty", "Blocked Qty"}, {"unitCost", "Unit Cost (INR)"},
                {"receiptDate", "GR Posting Date"}, {"lyingSince", "Lying Since"}, {"mfgDate", "Date of Manufacture"}, {"expiryDate", "SLED/BBD"},
                {"dateType", "Date Type"}, {"lastIssueDate", "Last Posting Date"}, {"blockReason", "Block Reason"}, {"remarks", "Remarks"}};
        for (String[] a : app) APP.put(a[0], List.of(a[1], a[0]));
        APP.put("receiptDate", List.of("GR Posting Date", "GRN / Receipt Date", "receiptDate"));
        APP.put("mfgDate", List.of("Date of Manufacture", "Manufacturing Date", "mfgDate"));
        APP.put("expiryDate", List.of("SLED/BBD", "Expiry / Retest Date", "expiryDate"));
        APP.put("lastIssueDate", List.of("Last Posting Date", "Last Issue Date", "lastIssueDate"));
    }

    // ------------------------------------------------------------------ reading
    public List<Map<String, String>> read(MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file is empty or missing");
        }
        String n = Objects.requireNonNullElse(file.getOriginalFilename(), "").toLowerCase(Locale.ROOT);
        return readBytes(file.getBytes(), n);
    }

    public List<Map<String, String>> readBytes(byte[] bytes, String fileName) throws Exception {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Uploaded file is empty (0 bytes)");
        }
        String n = Objects.requireNonNullElse(fileName, "").toLowerCase(Locale.ROOT);
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            return readStream(in, bytes, n);
        }
    }

    private List<Map<String, String>> readStream(InputStream in, byte[] rawBytes, String lowerName) throws Exception {
        boolean excelExt = lowerName.endsWith(".xlsx") || lowerName.endsWith(".xls") || lowerName.endsWith(".xlsm");
        boolean csvExt = lowerName.endsWith(".csv");
        boolean looksCsv = looksLikeCsv(rawBytes);
        boolean excelSig = hasExcelSignature(rawBytes);
        boolean useCsv = csvExt || (!excelExt && looksCsv) || (excelExt && looksCsv) || (!excelExt && !excelSig && looksCsv);
        // Extensionless/unknown-name files (e.g. MATERIAL_INVENTORY) are treated as CSV when content is CSV.
        if (!excelExt && !csvExt) {
            if (looksCsv) {
                useCsv = true;
            } else if (excelSig) {
                useCsv = false;
            } else {
                throw new IllegalArgumentException("Unsupported file format");
            }
        }

        String detectedType = useCsv ? "CSV" : "EXCEL";
        log.info("Detected file: {}", lowerName);
        log.info("Detected type: {}", detectedType);
        log.info("Delimiter: {}", useCsv ? "," : "N/A");
        log.info("File size: {}", rawBytes != null ? rawBytes.length : -1);
        log.info("SHA-256: {}", rawBytes != null ? sha256Hex(rawBytes) : "N/A");
        log.info("Import started | file={}", lowerName);

        List<List<String>> aoa;
        if (useCsv) {
            aoa = readCsv(rawBytes != null ? new ByteArrayInputStream(rawBytes) : in);
        } else {
            if (!excelExt && !excelSig) {
                throw new IllegalArgumentException("Unsupported file format");
            }
            try {
                aoa = readExcel(in, rawBytes, lowerName);
            } catch (IllegalArgumentException e) {
                // If a file was named .xlsx but is actually CSV content, parse as CSV.
                if (looksCsv) {
                    log.info("File '{}' has Excel extension/name but CSV content; falling back to CSV parser", lowerName);
                    aoa = readCsv(rawBytes != null ? new ByteArrayInputStream(rawBytes) : in);
                    useCsv = true; // ensure CSV-only Material normalization applies
                } else if (e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("invalid or corrupted excel file")) {
                    throw new IllegalArgumentException("Unsupported file format");
                } else {
                    throw e;
                }
            }
        }
        int h = 0;
        for (int i = 0; i < Math.min(10, aoa.size()); i++) {
            if (aoa.get(i).stream().filter(v -> v != null && !v.isBlank()).count() >= 2) {
                h = i;
                break;
            }
        }
        if (aoa.isEmpty()) return List.of();
        List<String> header = aoa.get(h).stream().map(v -> v == null ? "" : v.trim()).toList();
        // CSV-only: normalize ONLY the "Material" (Material Number) column by header match.
        // Remove leading zeros only; keep as String identifier. Do not touch any other column.
        Set<Integer> materialCols = new HashSet<>();
        if (useCsv) {
            for (int c = 0; c < header.size(); c++) {
                if (isMaterialNumberHeader(header.get(c))) materialCols.add(c);
            }
        }
        List<Map<String, String>> rows = new ArrayList<>(Math.max(0, aoa.size() - h - 1));
        for (int i = h + 1; i < aoa.size(); i++) {
            List<String> r = aoa.get(i);
            if (r == null || r.stream().allMatch(v -> v == null || v.isBlank())) continue;
            Map<String, String> o = new LinkedHashMap<>(header.size() * 2);
            for (int c = 0; c < header.size(); c++) {
                String colName = header.get(c);
                if (!colName.isEmpty()) {
                    String val = c < r.size() && r.get(c) != null ? r.get(c) : "";
                    if (materialCols.contains(c)) {
                        val = normalizeMaterialNumber(val);
                    }
                    o.put(colName, val);
                }
            }
            rows.add(o);
        }
        return rows;
    }

    private List<List<String>> readExcel(InputStream in, byte[] rawBytes, String lowerName) throws Exception {
        ZipSecureFile.setMinInflateRatio(0.0001);
        if (lowerName.endsWith(".xlsx") || lowerName.endsWith(".xlsm")) {
            try {
                return readXlsxStreaming(rawBytes != null ? new ByteArrayInputStream(rawBytes) : in);
            } catch (Exception streamEx) {
                log.debug("Streaming XLSX parser fallback for {}: {}", lowerName, streamEx.getMessage());
                if (rawBytes != null) {
                    try {
                        return readExcelWorkbook(new ByteArrayInputStream(rawBytes));
                    } catch (Exception wbEx) {
                        throw new IllegalArgumentException("Invalid or corrupted Excel file '" + lowerName + "': " + wbEx.getMessage(), wbEx);
                    }
                }
                throw new IllegalArgumentException("Invalid or corrupted Excel file '" + lowerName + "': " + streamEx.getMessage(), streamEx);
            }
        }
        try {
            return readExcelWorkbook(rawBytes != null ? new ByteArrayInputStream(rawBytes) : in);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid or corrupted Excel file '" + lowerName + "': " + e.getMessage(), e);
        }
    }

    /**
     * Memory-efficient streaming SAX parser for large .xlsx/.xlsm files (e.g., 40,000+ SAP rows).
     * Avoids loading the full XML DOM (XSSFWorkbook) into heap memory.
     */
    private List<List<String>> readXlsxStreaming(InputStream in) throws Exception {
        try (OPCPackage pkg = OPCPackage.open(in)) {
            ReadOnlySharedStringsTable strings = new ReadOnlySharedStringsTable(pkg, false);
            XSSFReader xssfReader = new XSSFReader(pkg);
            StylesTable styles = xssfReader.getStylesTable();
            XSSFReader.SheetIterator iter = (XSSFReader.SheetIterator) xssfReader.getSheetsData();

            byte[] fallbackFirstSheet = null;
            byte[] targetSheetBytes = null;
            while (iter.hasNext()) {
                try (InputStream sheetIn = iter.next()) {
                    String sheetName = iter.getSheetName();
                    byte[] sheetBytes = sheetIn.readAllBytes();
                    if (fallbackFirstSheet == null) {
                        fallbackFirstSheet = sheetBytes;
                    }
                    if (sheetName != null && sheetName.matches("(?i)sap stock|inventory|template|data|sheet1|summary")) {
                        targetSheetBytes = sheetBytes;
                        break;
                    }
                }
            }

            byte[] chosen = targetSheetBytes != null ? targetSheetBytes : fallbackFirstSheet;
            if (chosen == null) return List.of();

            List<List<String>> out = new ArrayList<>(4096);
            DataFormatter fmt = new DataFormatter() {
                @Override
                public String formatRawCellContents(double value, int formatIndex, String formatString, boolean use1904Windowing) {
                    if (DateUtil.isADateFormat(formatIndex, formatString) && DateUtil.isValidExcelDate(value)) {
                        Date d = DateUtil.getJavaDate(value, use1904Windowing);
                        if (d != null) {
                            return d.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().toString();
                        }
                    }
                    return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
                }
            };

            XSSFSheetXMLHandler.SheetContentsHandler sheetHandler = new XSSFSheetXMLHandler.SheetContentsHandler() {
                private List<String> currentRow = new ArrayList<>(24);

                @Override
                public void startRow(int rowNum) {
                    currentRow = new ArrayList<>(24);
                }

                @Override
                public void endRow(int rowNum) {
                    out.add(currentRow);
                }

                @Override
                public void cell(String cellReference, String formattedValue, XSSFComment comment) {
                    int colIdx = columnIndex(cellReference, currentRow.size());
                    while (currentRow.size() < colIdx) {
                        currentRow.add("");
                    }
                    currentRow.add(formattedValue != null ? formattedValue : "");
                }
            };

            XMLReader parser = XMLHelper.newXMLReader();
            ContentHandler handler = new XSSFSheetXMLHandler(styles, null, strings, sheetHandler, fmt, false);
            parser.setContentHandler(handler);
            try (InputStream sheetStream = new ByteArrayInputStream(chosen)) {
                parser.parse(new InputSource(sheetStream));
            }
            return out;
        }
    }

    private static int columnIndex(String cellReference, int fallbackCol) {
        if (cellReference == null || cellReference.isEmpty()) return fallbackCol;
        int col = 0;
        int len = cellReference.length();
        for (int i = 0; i < len; i++) {
            char ch = cellReference.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                col = col * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                col = col * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return col > 0 ? col - 1 : fallbackCol;
    }

    private List<List<String>> readExcelWorkbook(InputStream in) throws Exception {
        try (Workbook wb = WorkbookFactory.create(in)) {
            if (wb.getNumberOfSheets() == 0) return List.of();
            Sheet sh = null;
            for (int i = 0; i < wb.getNumberOfSheets(); i++)
                if (wb.getSheetName(i).matches("(?i)sap stock|inventory|template|data|sheet1|summary")) { sh = wb.getSheetAt(i); break; }
            if (sh == null) sh = wb.getSheetAt(0);
            List<List<String>> out = new ArrayList<>();
            DataFormatter fmt = new DataFormatter();
            for (Row row : sh) {
                List<String> r = new ArrayList<>();
                for (int c = 0; c < Math.max(0, row.getLastCellNum()); c++) {
                    Cell cell = row.getCell(c);
                    if (cell == null) { r.add(""); continue; }
                    CellType t = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
                    if (t == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell))
                        r.add(cell.getDateCellValue().toInstant().atZone(ZoneId.systemDefault()).toLocalDate().toString());
                    else if (t == CellType.NUMERIC) r.add(BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros().toPlainString());
                    else r.add(fmt.formatCellValue(cell));
                }
                out.add(r);
            }
            return out;
        }
    }

    private List<List<String>> readCsv(InputStream in) throws Exception {
        String text = new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\uFEFF", "");
        String first = text.lines().findFirst().orElse("");
        long tabs = first.chars().filter(ch -> ch == '\t').count(), semis = first.chars().filter(ch -> ch == ';').count(), commas = first.chars().filter(ch -> ch == ',').count();
        char delim = tabs > commas && tabs >= semis ? '\t' : semis > commas ? ';' : ',';
        log.info("CSV parsing | delimiter='{}' | headerPreview={}", delim == '\t' ? "\\t" : String.valueOf(delim),
                first.length() > 200 ? first.substring(0, 200) + "..." : first);
        List<List<String>> rows = new ArrayList<>(); List<String> row = new ArrayList<>(); StringBuilder cur = new StringBuilder(); boolean q = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (q) { if (c == '"') { if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cur.append('"'); i++; } else q = false; } else cur.append(c); }
            else if (c == '"') q = true;
            else if (c == delim) { row.add(cur.toString()); cur.setLength(0); }
            else if (c == '\n' || c == '\r') { if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++; row.add(cur.toString()); rows.add(row); row = new ArrayList<>(); cur.setLength(0); }
            else cur.append(c);
        }
        if (cur.length() > 0 || !row.isEmpty()) { row.add(cur.toString()); rows.add(row); }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Invalid CSV file: no rows found");
        }
        return rows;
    }

    private static boolean looksLikeCsv(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return false;
        // XLSX is a ZIP container (PK..); XLS is BIFF OLE; do not mis-detect as CSV.
        if (hasExcelSignature(bytes)) return false;
        int sample = Math.min(bytes.length, 1024);
        int printable = 0;
        int commas = 0;
        int semis = 0;
        int tabs = 0;
        int lines = 0;
        for (int i = 0; i < sample; i++) {
            byte b = bytes[i];
            if (b == 0) return false;
            if (b == '\n') lines++;
            if (b == '\n' || b == '\r' || b == '\t' || (b >= 32 && b < 127)) printable++;
            if (b == ',') commas++;
            if (b == ';') semis++;
            if (b == '\t') tabs++;
        }
        boolean delimiterPresent = (commas + semis + tabs) > 0;
        return printable >= sample * 0.85 && delimiterPresent && (lines >= 0);
    }

    private static boolean hasExcelSignature(byte[] bytes) {
        if (bytes == null || bytes.length < 4) return false;
        // ZIP (xlsx/xlsm)
        if (bytes[0] == 0x50 && bytes[1] == 0x4B && bytes[2] == 0x03 && bytes[3] == 0x04) return true;
        // OLE2 (xls)
        return bytes[0] == (byte) 0xD0 && bytes[1] == (byte) 0xCF && bytes[2] == (byte) 0x11 && bytes[3] == (byte) 0xE0;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "unavailable";
        }
    }

    // ------------------------------------------------------------------ mapping
    record Built(InventoryItem rec, List<String> errs, List<String> warns, int src, boolean excluded) {}

    private List<Built> map(List<Map<String, String>> rows, boolean sap, List<String> missing, MasterLookup.Ctx ctx) {
        return map(rows, sap, missing, current.allowedPlants(), false, true, ctx);
    }

    private List<Built> map(List<Map<String, String>> rows, boolean sap, List<String> missing, Set<String> allowedScope,
                            boolean strictMasterPlant, MasterLookup.Ctx ctx) {
        return map(rows, sap, missing, allowedScope, strictMasterPlant, true, ctx);
    }

    /**
     * @param keepExcludedRows master-excluded material types are retained as warnings with a fallback category;
     *                         when false they remain hard validation errors for legacy strict callers.
     */
    private List<Built> map(List<Map<String, String>> rows, boolean sap, List<String> missing, Set<String> allowedScope,
                            boolean strictMasterPlant, boolean keepExcludedRows, MasterLookup.Ctx ctx) {
        Map<String, List<String>> M = sap ? SAPSTOCK : APP;
        Set<String> keys = new LinkedHashSet<>();
        if (!rows.isEmpty()) {
            keys.addAll(rows.get(0).keySet());
        }
        Map<String, String> hidx = new HashMap<>();
        keys.forEach(k -> hidx.put(Parsing.norm(k), k));
        Map<String, String> col = new HashMap<>();
        M.forEach((f, names) -> names.stream().map(n -> hidx.get(Parsing.norm(n))).filter(Objects::nonNull).findFirst().ifPresentOrElse(k -> col.put(f, k), () -> missing.add(f)));
        Map<String, List<String>> sum = new HashMap<>();
        if (sap) SAPSTOCK_SUM.forEach((f, names) -> { List<String> ks = names.stream().map(n -> hidx.get(Parsing.norm(n))).filter(Objects::nonNull).toList(); if (!ks.isEmpty()) sum.put(f, ks); });
        MasterLookup.Ctx activeCtx = ctx != null ? ctx : lookup.ctx();
        List<Built> out = new ArrayList<>(rows.size());
        int i = 1;
        for (Map<String, String> r : rows) {
            i++;
            Map<String, String> raw = new HashMap<>(col.size() * 2);
            col.forEach((f, k) -> raw.put(f, r.getOrDefault(k, "")));
            Map<String, Double> sums = new HashMap<>(sum.size() * 2);
            sum.forEach((f, ks) -> {
                double total = 0.0;
                for (String k : ks) total += Parsing.num(r.get(k));
                sums.put(f, total);
            });
            out.add(build(raw, sums, activeCtx, i, allowedScope, strictMasterPlant, keepExcludedRows));
        }
        return out;
    }

    /**
     * Material Number is an identifier (keep as String). Remove ONLY leading zeros.
     * Examples: 000000000011000293 -> 11000293, 000000000011002010 -> 11002010, 0000 -> 0.
     * Applied ONLY to Material/Material Code/Material Number columns during CSV parsing.
     */
    static String normalizeMaterialNumber(String raw) {
        if (raw == null) return "";
        String v = raw.trim();
        if (v.isEmpty()) return "";
        // String-only: do not parse numerically (Material is an identifier).
        return v.replaceFirst("^0+(?!$)", "");
    }

    static boolean isMaterialNumberHeader(String header) {
        if (header == null || header.isBlank()) return false;
        String n = Parsing.norm(header);
        // Match SAP/app Material Number header only (not Batch / Material Description / Material Type / etc.)
        return n.equals("material") || n.equals("materialcode") || n.equals("materialnumber")
                || n.equals("materialno") || n.equals("materialid");
    }

    // ------------------------------------------------------------------ row build
    /** Port of buildRec: validation, master mapping, and non-fatal master warnings. */
    private Built build(Map<String, String> raw, Map<String, Double> sums, MasterLookup.Ctx ctx, int src,
                        Set<String> allowedScope, boolean strictMasterPlant, boolean keepExcludedRows) {
        List<String> errs = new ArrayList<>(), warns = new ArrayList<>();
        java.util.function.Function<String, String> s = k -> Objects.requireNonNullElse(raw.get(k), "").trim();
        String pv = s.apply("plant");
        Optional<Plant> pm = ctx.plant(pv);
        if (pv.isEmpty()) errs.add("Plant missing");
        else if (pm.isEmpty()) warns.add("Plant \"" + pv + "\" not in plant master — source value retained");
        String plant = pm.map(Plant::getName).orElse(pv);
        String bu = ctx.bu(s.apply("bu"));
        if (bu.isEmpty()) bu = pm.map(Plant::getBuCode).orElse("");
        boolean excluded = false;
        String mtv = s.apply("matType");
        Optional<MaterialTypeMap> mt = ctx.mtype(mtv, bu);
        String cat = mt.map(MaterialTypeMap::getCategory).filter(MAT_TYPES::contains).orElse(mt.isPresent() ? "" : MasterLookup.catFromText(mtv));
        Optional<MaterialGroupMap> mg = ctx.mgroup(s.apply("matGroup"));
        if (mt.isPresent() && "Exclude".equalsIgnoreCase(mt.get().getCategory())) {
            excluded = true;
            if (keepExcludedRows) warns.add("Material type " + mtv + " is marked Exclude in master; source row retained with fallback category");
            else errs.add("Excluded: material type " + mtv + " is not tracked as inventory");
        } else if (mt.isEmpty() && cat.isEmpty() && mg.isPresent() && "Exclude".equalsIgnoreCase(mg.get().getCategory())) {
            excluded = true;
            if (keepExcludedRows) warns.add("Material group " + mg.get().getSapCode() + " is marked Exclude in master; source row retained with fallback category");
            else errs.add("Excluded: material group " + mg.get().getSapCode() + " is not tracked as inventory");
        }
        if (cat.isEmpty() && mg.isPresent() && mg.get().getCategory() != null && MAT_TYPES.contains(mg.get().getCategory())) cat = mg.get().getCategory();
        if (cat.isEmpty() && mg.isPresent() && mg.get().getDepartment() != null) cat = "Consumable";

        String code = s.apply("code"), name = s.apply("name");
        String effectiveBu = bu.isEmpty() ? "API" : bu;

        // Resolve dynamic BU-specific category (e.g. 100* is RM for Formulation, FG for API) before department mapping
        if (!excluded && !code.isEmpty()) {
            String resolvedCat = ctx.resolveCategory(code, effectiveBu, cat);
            if ("Exclude".equalsIgnoreCase(resolvedCat)) {
                excluded = true;
                if (keepExcludedRows) warns.add("Material series for " + code + " is marked Exclude in master; source row retained with fallback category");
                else errs.add("Excluded: material series for " + code + " is not tracked as inventory");
            } else if (resolvedCat != null && !resolvedCat.isBlank() && MAT_TYPES.contains(resolvedCat)) {
                cat = resolvedCat;
            }
        }

        if (cat.isEmpty() || !MAT_TYPES.contains(cat)) {
            if (!excluded || keepExcludedRows)
                warns.add(mtv.isEmpty() ? "Category missing — set to Raw Material" : "Category \"" + mtv + "\" not mapped — set to Raw Material");
            cat = "Raw Material";
        }

        String dept = null, sub = s.apply("subCat");
        if ("Consumable".equals(cat)) {
            dept = MasterLookup.dept(s.apply("dept"));
            if (dept.isEmpty() && mg.isPresent() && mg.get().getDepartment() != null) dept = MasterLookup.dept(mg.get().getDepartment());
            if (dept.isEmpty() && mt.isPresent() && mt.get().getDepartment() != null) dept = MasterLookup.dept(mt.get().getDepartment());
            if (dept.isEmpty() || !DEPTS.contains(dept)) dept = "Other";
            if (sub.isEmpty() && mg.isPresent()) sub = Objects.requireNonNullElse(mg.get().getSubCategory(), Objects.requireNonNullElse(mg.get().getDescription(), ""));
        }

        String lv = s.apply("storageLoc");
        Optional<StorageLocation> lm = ctx.sloc(lv, plant);
        if (!lv.isEmpty() && lm.isEmpty()) warns.add("Storage location \"" + lv + "\" not in master");
        double u = Parsing.num(raw.get("unrestrictedQty")), q = Parsing.num(raw.get("qualityQty"));
        double b = sums.containsKey("blockedQty") ? sums.get("blockedQty") : Parsing.num(raw.get("blockedQty"));
        if (u < 0 || q < 0 || b < 0) errs.add("Negative quantity");
        if (u + q + b == 0) warns.add("Zero stock quantity");
        double cost = Parsing.num(raw.get("unitCost"));
        if (cost == 0 && sums.containsKey("totalValue") && u + q + b > 0) cost = sums.get("totalValue") / (u + q + b);
        if (cost == 0) warns.add("No unit cost / value — value will show as ₹0");
        Map<String, LocalDate> dates = new HashMap<>(8);
        for (String f : List.of("receiptDate", "lyingSince", "mfgDate", "expiryDate", "lastIssueDate")) {
            try { dates.put(f, Parsing.date(raw.get(f))); } catch (IllegalArgumentException e) {
                if (strictMasterPlant) errs.add(e.getMessage());
                else warns.add(e.getMessage());
                dates.put(f, null);
            }
        }
        if (dates.get("receiptDate") == null && dates.get("lyingSince") == null) warns.add("No GR Posting Date — inventory age cannot be calculated");
        if (dates.get("mfgDate") != null && dates.get("expiryDate") != null && dates.get("expiryDate").isBefore(dates.get("mfgDate"))) warns.add("SLED/BBD is before Date of Manufacture");
        if (dates.get("lastIssueDate") != null && dates.get("receiptDate") != null && dates.get("lastIssueDate").isBefore(dates.get("receiptDate"))) dates.put("lastIssueDate", null);
        if (SHELF_TYPES.contains(cat) && dates.get("expiryDate") == null && (!excluded || keepExcludedRows))
            warns.add("No SLED/BBD — expiry cannot be monitored");
        if (code.isEmpty()) errs.add("Material code missing");
        if (name.isEmpty()) { name = code; if (!code.isEmpty()) warns.add("Description missing — code used"); }
        if (!plant.isEmpty() && allowedScope != null && !allowedScope.contains(plant)) errs.add("Plant \"" + plant + "\" outside your data access");

        InventoryItem it = new InventoryItem();
        it.setBuCode(trunc(effectiveBu, 40));
        it.setPlant(trunc(plant, 80));
        it.setMatType(trunc(cat, 40));
        it.setDepartment(trunc(dept, 20));
        it.setSubCategory(sub.isEmpty() ? null : trunc(sub, 120));
        it.setCode(trunc(code, 40));
        it.setName(trunc(name, 200));
        it.setBatch(trunc(s.apply("batch"), 40));
        it.setUom(s.apply("uom").isEmpty() ? null : trunc(s.apply("uom"), 10));
        // Keep a non-null identity value: V19 makes storage_loc part of the unique key.
        String resolvedLoc = lm.map(StorageLocation::getName).orElse(lv.isEmpty() ? "" : lv);
        it.setStorageLoc(trunc(resolvedLoc, 80));
        it.setUnrestrictedQty(bd(Math.max(0, u), 3));
        it.setQualityQty(bd(Math.max(0, q), 3));
        it.setBlockedQty(bd(Math.max(0, b), 3));
        it.setUnitCost(bd(Math.max(0, cost), 4));
        it.setReceiptDate(dates.get("receiptDate"));
        it.setLyingSince(dates.get("lyingSince"));
        it.setMfgDate(dates.get("mfgDate"));
        it.setExpiryDate(dates.get("expiryDate"));
        it.setLastIssueDate(dates.get("lastIssueDate"));
        String dt = s.apply("dateType");
        it.setDateType(dt.toLowerCase(Locale.ROOT).contains("retest") || (dt.isEmpty() && (cat.equals("Raw Material") || cat.equals("Intermediate"))) ? "Retest" : "Expiry");
        it.setBlockReason(s.apply("blockReason").isEmpty() ? null : trunc(s.apply("blockReason"), 200));
        List<String> rem = new ArrayList<>();
        if (!s.apply("remarks").isEmpty()) rem.add(s.apply("remarks"));
        if (sums.getOrDefault("transitQty", 0.0) != 0 || sums.getOrDefault("transitValue", 0.0) != 0)
            rem.add("In transit: " + sums.getOrDefault("transitQty", 0.0) + " · ₹" + Math.round(sums.getOrDefault("transitValue", 0.0)));
        it.setRemarks(rem.isEmpty() ? null : trunc(String.join(" · ", rem), 500));
        return new Built(it, errs, warns, src, excluded);
    }

    private static String trunc(String s, int max) {
        if (s == null) return null;
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static BigDecimal bd(double v, int scale) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return BigDecimal.ZERO.setScale(scale, RoundingMode.HALF_UP);
        return BigDecimal.valueOf(v).setScale(scale, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ preview / commit
    @Transactional(timeout = IMPORT_TIMEOUT_SECONDS, rollbackFor = Exception.class)
    public ImportResult run(MultipartFile file, String format, String mode, LocalDate asOf, boolean commit) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file is empty or missing");
        }
        return runBytes(file.getBytes(), file.getOriginalFilename(), format, mode, asOf, commit);
    }

    @Transactional(timeout = IMPORT_TIMEOUT_SECONDS, rollbackFor = Exception.class)
    public ImportResult runBytes(byte[] fileBytes, String originalFilename, String format, String mode, LocalDate asOf, boolean commit) throws Exception {
        long started = System.currentTimeMillis();
        String safeFileName = (originalFilename == null || originalFilename.isBlank()) ? "Inventory_Import.xlsx" : originalFilename;
        List<String> importLog = new ArrayList<>();
        String startLine = String.format("IMPORT START | file=%s | mode=%s | format=%s | at=%s",
                safeFileName, mode, format, java.time.OffsetDateTime.now());
        importLog.add(startLine);
        log.info(startLine);

        List<Map<String, String>> rows = readBytes(fileBytes, safeFileName);
        if (rows.isEmpty()) throw new IllegalArgumentException("No data rows found in '" + safeFileName + "'");
        boolean sap = switch (format == null ? "AUTO" : format) {
            case "SAPSTOCK" -> true; case "APP" -> false;
            default -> rows.get(0).keySet().stream().anyMatch(k -> Parsing.norm(k).equals("unrestricted"));
        };
        String effectiveMode = (mode == null || mode.isBlank()) ? "upsert" : mode;
        if ("history".equals(effectiveMode) && asOf == null) throw new IllegalArgumentException("Enter the 'As of' date for the historical snapshot");

        MasterLookup.Ctx ctx = lookup.ctx();
        List<String> missing = new ArrayList<>();
        List<Built> built = map(rows, sap, missing, ctx);
        // Master-excluded rows are retained with a fallback category and an explicit warning so no source row disappears.
        long retainedExcludedRows = built.stream().filter(Built::excluded).count();
        List<Built> failedRows = built.stream().filter(b -> !b.errs().isEmpty()).toList();
        List<Built> importableRows = built.stream().filter(b -> b.errs().isEmpty()).toList();
        int warningRows = (int) built.stream().filter(b -> !b.warns().isEmpty()).count();

        // Identity includes storage location. Blank batches are kept as "" and remain distinct per location.
        Map<String, Built> uniq = new LinkedHashMap<>(Math.max(16, importableRows.size() * 2));
        for (Built b : importableRows) uniq.put(b.rec().importKey(), b);
        int duplicateRows = importableRows.size() - uniq.size();
        int skippedRows = failedRows.size() + duplicateRows;

        Map<String, InventoryItem> existingIdx = new HashMap<>();
        if (!"history".equals(effectiveMode) && (!"replace".equals(effectiveMode) || !commit)) {
            repo.findAll().forEach(i -> existingIdx.put(i.importKey(), i));
        }
        int updates = "upsert".equals(effectiveMode) ? (int) uniq.keySet().stream().filter(existingIdx::containsKey).count() : 0;
        Thresholds t = settings.thresholds();
        double value = uniq.values().stream().mapToDouble(b -> calc.calc(b.rec(), t, ctx).value()).sum();
        int added = 0, updated = 0;
        long databaseRows = repo.count();

        int expectedInserted = Math.max(0, uniq.size() - updates);
        String progressLine = String.format(
                "IMPORT PROGRESS | file=%s | rowsRead=%d | rowsProcessed=%d | ready=%d | inserted=%d | updated=%d | failed=%d | skipped=%d | warnings=%d | retainedExcluded=%d",
                safeFileName, rows.size(), rows.size(), uniq.size(), "upsert".equals(effectiveMode) ? expectedInserted : added,
                "upsert".equals(effectiveMode) ? updates : updated, failedRows.size(), skippedRows, warningRows, retainedExcludedRows);
        importLog.add(progressLine);
        log.info(progressLine);
        if (!failedRows.isEmpty()) {
            failedRows.forEach(b -> log.warn("IMPORT ROW FAILED | row={} | plant={} | material={} | batch={} | reason={}",
                    b.src(), b.rec().getPlant(), b.rec().getCode(), b.rec().getBatch(), String.join("; ", b.errs())));
        }

        if (commit) {
            switch (effectiveMode) {
                case "history" -> {
                    List<CalcItem> list = uniq.values().stream().map(b -> calc.calc(b.rec(), t, asOf, ctx)).toList();
                    snapshots.take("import", asOf, list);
                    added = list.size();
                }
                case "replace" -> {
                    Set<String> allowed = current.allowedPlants();
                    if (allowed == null) repo.deleteAllInBatch(); else repo.deleteByPlantIn(allowed);
                    repo.flush();
                    saveInChunks(uniq.values().stream().map(Built::rec).toList());
                    added = uniq.size();
                }
                case "add" -> {
                    List<InventoryItem> fresh = uniq.values().stream().map(Built::rec)
                            .filter(r -> !existingIdx.containsKey(r.importKey())).toList();
                    saveInChunks(fresh);
                    added = fresh.size();
                }
                default -> {
                    List<InventoryItem> save = new ArrayList<>(uniq.size());
                    for (Built b : uniq.values()) {
                        InventoryItem cur = existingIdx.get(b.rec().importKey());
                        if (cur != null) { copy(b.rec(), cur); save.add(cur); updated++; } else { save.add(b.rec()); added++; }
                    }
                    saveInChunks(save);
                }
            }
            databaseRows = repo.count();
            SyncLog l = new SyncLog();
            l.setSource(trunc(("history".equals(effectiveMode) ? "Historical snapshot (" : "File import (") + safeFileName + ")", 200));
            l.setRecords(uniq.size()); l.setStatus("OK");
            l.setMessage(trunc(rows.size() + " rows read · " + added + " added · " + updated + " updated · "
                    + retainedExcludedRows + " master-excluded rows retained · " + duplicateRows + " duplicates · "
                    + failedRows.size() + " failed · databaseRows=" + databaseRows, 1000));
            syncLog.save(l);
            settings.update(Map.of("sync.source", l.getSource(), "sync.lastRefresh", java.time.OffsetDateTime.now().toString()), current.require().getUsername());
            if (!"history".equals(effectiveMode)) snapshots.take("auto", null, null);
            audit.log("Imported inventory", safeFileName + " · " + effectiveMode + " · " + added + " added, " + updated + " updated", "inventory", null, null);
            dataQuality.recordImport(
                    "history".equals(effectiveMode) ? "Historical snapshot" : "File import",
                    "history".equals(effectiveMode) ? "HISTORY" : (sap ? "SAPSTOCK" : "APP"),
                    safeFileName, uniq.size(), current.username().orElse("system"));
            String completeLine = String.format(
                    "IMPORT COMPLETE | file=%s | total=%d | successful=%d | inserted=%d | updated=%d | failed=%d | warnings=%d | skipped=%d | retainedExcluded=%d | databaseRows=%d | durationMs=%d",
                    safeFileName, rows.size(), uniq.size(), added, updated, failedRows.size(), warningRows,
                    skippedRows, retainedExcludedRows, databaseRows, System.currentTimeMillis() - started);
            importLog.add(completeLine);
            log.info(completeLine);
        }

        List<ImportRow> preview = previewRows(built);
        int inserted = commit ? added : Math.max(0, uniq.size() - updates);
        int reportedUpdated = commit ? updated : updates;
        boolean success = failedRows.isEmpty() && duplicateRows == 0;
        return new ImportResult(safeFileName, sap ? "SAPSTOCK" : "APP", effectiveMode, rows.size(), uniq.size(),
                warningRows, skippedRows, failedRows.size(), duplicateRows, inserted, reportedUpdated, value, missing,
                preview, commit, safeFileName, rows.size(), rows.size(), inserted, reportedUpdated,
                skippedRows, failedRows.size(), warningRows, databaseRows, success,
                System.currentTimeMillis() - started, List.copyOf(importLog));
    }

    /** Persist in bounded chunks; every chunk is committed by the surrounding transaction but the loop never stops early. */
    private int saveInChunks(List<InventoryItem> items) {
        int saved = 0;
        List<InventoryItem> chunk = new ArrayList<>(Math.min(IMPORT_CHUNK_SIZE, Math.max(1, items.size())));
        for (InventoryItem item : items) {
            chunk.add(item);
            if (chunk.size() >= IMPORT_CHUNK_SIZE) {
                repo.saveAll(chunk);
                repo.flush();
                if (entityManager != null) entityManager.clear();
                saved += chunk.size();
                chunk = new ArrayList<>(IMPORT_CHUNK_SIZE);
            }
        }
        if (!chunk.isEmpty()) {
            repo.saveAll(chunk);
            repo.flush();
            if (entityManager != null) entityManager.clear();
            saved += chunk.size();
        }
        return saved;
    }

    private record PreparedAutomatedImport(
            List<Map<String, String>> rows,
            boolean sap,
            List<Built> built,
            Map<String, Built> uniq,
            int duplicates,
            int warningRows,
            List<String> missing,
            MasterLookup.Ctx ctx,
            double value,
            long retainedExcludedRows) {}

    /**
     * Shared parse + strict validation stage for every automated import path.
     * Nothing is written here, so a structural/row error can never partially overwrite inventory.
     */
    private PreparedAutomatedImport prepareAutomatedImport(
            byte[] fileBytes, String fileName, Set<String> allowedPlants) throws Exception {
        List<Map<String, String>> rows = readBytes(fileBytes, fileName);
        if (rows.isEmpty()) throw new IllegalArgumentException("No data rows found in Excel file '" + fileName + "'");

        boolean sap = rows.get(0).keySet().stream()
                .anyMatch(k -> Parsing.norm(k).equals("unrestricted") || Parsing.norm(k).equals("material"));
        MasterLookup.Ctx ctx = lookup.ctx();
        List<String> missing = new ArrayList<>();
        List<Built> built = map(rows, sap, missing, allowedPlants, true, ctx);

        List<String> requiredMissing = new ArrayList<>();
        if (missing.contains("code")) requiredMissing.add("Material / Material Code");
        if (missing.contains("plant")) requiredMissing.add("Plant");
        if (!requiredMissing.isEmpty()) {
            throw new IllegalArgumentException("Missing required SAP columns: " + String.join(", ", requiredMissing));
        }
        if (missing.contains("name")) {
            throw new IllegalArgumentException("Required column 'Material Description' is missing.");
        }

        long retainedExcludedRows = built.stream().filter(Built::excluded).count();
        int warningRows = (int) built.stream().filter(b -> !b.warns().isEmpty()).count();
        List<Built> failedRows = built.stream().filter(b -> !b.errs().isEmpty()).toList();
        if (!failedRows.isEmpty()) {
            Built firstFail = failedRows.get(0);
            String errSummary = "Row " + firstFail.src() + ": " + String.join("; ", firstFail.errs());
            if (failedRows.size() > 1) {
                errSummary += " (and " + (failedRows.size() - 1) + " more invalid row(s))";
            }
            throw new IllegalArgumentException("Validation failed — existing inventory preserved. " + errSummary);
        }

        List<Built> ok = built.stream().filter(b -> b.errs().isEmpty()).toList();
        if (ok.isEmpty()) {
            throw new IllegalArgumentException("Validation failed — no valid inventory rows found to import.");
        }

        // Identity includes storage location and batch; the last occurrence wins within one file.
        Map<String, Built> uniq = new LinkedHashMap<>(Math.max(16, ok.size() * 2));
        ok.forEach(b -> uniq.put(b.rec().importKey(), b));
        int duplicates = ok.size() - uniq.size();

        Thresholds t = settings.thresholds();
        double value = uniq.values().stream().mapToDouble(b -> calc.calc(b.rec(), t, ctx).value()).sum();
        return new PreparedAutomatedImport(rows, sap, built, uniq, duplicates, warningRows, missing,
                ctx, value, retainedExcludedRows);
    }

    /**
     * Legacy mode retained for explicit administrative use: validates the entire file first,
     * then replaces inventory within the authorized scope.
     */
    @Transactional(timeout = IMPORT_TIMEOUT_SECONDS, rollbackFor = Exception.class)
    public ImportResult runAutomatedReplaceInScope(
            byte[] fileBytes,
            String fileName,
            Set<String> allowedPlants,
            String executedBy,
            String sourceLabel) throws Exception {
        long started = System.currentTimeMillis();
        PreparedAutomatedImport p = prepareAutomatedImport(fileBytes, fileName, allowedPlants);

        if (allowedPlants == null) {
            repo.deleteAllInBatch();
        } else if (!allowedPlants.isEmpty()) {
            repo.deleteByPlantIn(allowedPlants);
        } else {
            throw new IllegalArgumentException("Authorized plant scope is empty — cannot replace inventory.");
        }
        repo.flush();

        List<InventoryItem> toSave = p.uniq().values().stream().map(Built::rec).toList();
        saveInChunks(toSave);
        int added = toSave.size();
        int skipped = p.duplicates();
        long databaseRows = repo.count();

        String actor = (executedBy != null && !executedBy.isBlank()) ? executedBy : current.username().orElse("system");
        String src = trunc((sourceLabel != null && !sourceLabel.isBlank()) ? sourceLabel : "Auto SAP import (" + fileName + ")", 200);

        SyncLog l = new SyncLog();
        l.setSource(src);
        l.setRecords(p.uniq().size());
        l.setStatus("OK");
        l.setMessage(trunc(p.rows().size() + " rows read · " + added + " added · 0 updated · "
                + p.retainedExcludedRows() + " master-excluded rows retained · " + p.duplicates() + " duplicates · "
                + "databaseRows=" + databaseRows, 1000));
        syncLog.save(l);

        settings.update(Map.of("sync.source", src, "sync.lastRefresh", java.time.OffsetDateTime.now().toString()), actor);
        snapshots.take("auto", null, null);
        audit.log("Imported inventory", fileName + " · REPLACE_IN_SCOPE · " + added + " added", "inventory", null, actor);
        dataQuality.recordImport("Automatic SAP import", "AUTOMATIC_SAP", fileName, p.uniq().size(), actor);

        return new ImportResult(fileName, p.sap() ? "SAPSTOCK" : "APP", "REPLACE_IN_SCOPE", p.rows().size(), p.uniq().size(),
                p.warningRows(), skipped, 0, p.duplicates(), added, 0, p.value(), p.missing(), previewRows(p.built()), true,
                fileName, p.rows().size(), p.rows().size(), added, 0, skipped, 0, p.warningRows(),
                databaseRows, true, System.currentTimeMillis() - started, List.of());
    }

    /**
     * Default automatic import mode: update existing inventory rows in place and insert genuinely new rows.
     * Uses the same four-part identity as manual imports, so repeated daily files never create duplicates.
     */
    @Transactional(timeout = IMPORT_TIMEOUT_SECONDS, rollbackFor = Exception.class)
    public ImportResult runAutomatedUpsertInScope(
            byte[] fileBytes,
            String fileName,
            Set<String> allowedPlants,
            String executedBy,
            String sourceLabel) throws Exception {
        long started = System.currentTimeMillis();
        PreparedAutomatedImport p = prepareAutomatedImport(fileBytes, fileName, allowedPlants);

        Map<String, InventoryItem> existingIdx = new HashMap<>();
        repo.findAll().forEach(i -> existingIdx.putIfAbsent(i.importKey(), i));

        List<InventoryItem> toSave = new ArrayList<>(p.uniq().size());
        int added = 0, updated = 0;
        for (Built b : p.uniq().values()) {
            InventoryItem existing = existingIdx.get(b.rec().importKey());
            if (existing != null) {
                copy(b.rec(), existing);
                toSave.add(existing);
                updated++;
            } else {
                toSave.add(b.rec());
                added++;
            }
        }
        saveInChunks(toSave);
        int skipped = p.duplicates();
        long databaseRows = repo.count();

        String actor = (executedBy != null && !executedBy.isBlank()) ? executedBy : current.username().orElse("system");
        String src = trunc((sourceLabel != null && !sourceLabel.isBlank()) ? sourceLabel : "Auto SAP import (" + fileName + ")", 200);

        SyncLog l = new SyncLog();
        l.setSource(src);
        l.setRecords(p.uniq().size());
        l.setStatus("OK");
        l.setMessage(trunc(p.rows().size() + " rows read · " + added + " inserted · " + updated + " updated · "
                + p.retainedExcludedRows() + " master-excluded rows retained · " + p.duplicates() + " duplicates · "
                + "databaseRows=" + databaseRows, 1000));
        syncLog.save(l);

        settings.update(Map.of("sync.source", src, "sync.lastRefresh", java.time.OffsetDateTime.now().toString()), actor);
        snapshots.take("auto", null, null);
        audit.log("Imported inventory", fileName + " · UPSERT · " + added + " added, " + updated + " updated",
                "inventory", null, actor);
        dataQuality.recordImport("Automatic SAP import", "AUTOMATIC_SAP", fileName, p.uniq().size(), actor);

        return new ImportResult(fileName, p.sap() ? "SAPSTOCK" : "APP", "UPSERT", p.rows().size(), p.uniq().size(),
                p.warningRows(), skipped, 0, p.duplicates(), added, updated, p.value(), p.missing(), previewRows(p.built()), true,
                fileName, p.rows().size(), p.rows().size(), added, updated, skipped, 0, p.warningRows(),
                databaseRows, true, System.currentTimeMillis() - started, List.of());
    }

    /** Every source row is returned with row/material/batch/plant/reason so no fixed preview cap hides data. */
    private static List<ImportRow> previewRows(List<Built> built) {
        List<Built> report = built.stream().filter(b -> !b.errs().isEmpty())
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        report.addAll(built.stream().filter(b -> b.errs().isEmpty()).toList());
        report.sort(java.util.Comparator.comparingInt(Built::src));
        return report.stream().map(b -> {
            InventoryItem r = b.rec();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("plant", r.getPlant()); m.put("matType", r.getMatType()); m.put("dept", r.getDepartment()); m.put("code", r.getCode());
            m.put("name", r.getName()); m.put("batch", r.getBatch()); m.put("u", r.getUnrestrictedQty()); m.put("q", r.getQualityQty()); m.put("b", r.getBlockedQty());
            m.put("unitCost", r.getUnitCost()); m.put("receiptDate", r.getReceiptDate()); m.put("expiryDate", r.getExpiryDate());
            String st = !b.errs().isEmpty() ? (b.excluded() ? "Excluded" : "Error") : !b.warns().isEmpty() ? "Warning" : "OK";
            return new ImportRow(b.src(), st, m, b.errs(), b.warns());
        }).toList();
    }

    private static void copy(InventoryItem s, InventoryItem d) {
        d.setBuCode(s.getBuCode()); d.setMatType(s.getMatType()); d.setDepartment(s.getDepartment()); d.setSubCategory(s.getSubCategory());
        d.setName(s.getName()); d.setUom(s.getUom()); d.setStorageLoc(s.getStorageLoc()); d.setUnrestrictedQty(s.getUnrestrictedQty());
        d.setQualityQty(s.getQualityQty()); d.setBlockedQty(s.getBlockedQty()); d.setUnitCost(s.getUnitCost()); d.setReceiptDate(s.getReceiptDate());
        d.setLyingSince(s.getLyingSince()); d.setMfgDate(s.getMfgDate()); d.setExpiryDate(s.getExpiryDate()); d.setDateType(s.getDateType());
        d.setLastIssueDate(s.getLastIssueDate()); d.setBlockReason(s.getBlockReason()); d.setRemarks(s.getRemarks());
    }
}
