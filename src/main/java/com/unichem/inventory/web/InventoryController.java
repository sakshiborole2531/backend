package com.unichem.inventory.web;

import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.AgingDetailPageDto;
import com.unichem.inventory.dto.Dtos.ApproveIssuesRequest;
import com.unichem.inventory.dto.Dtos.BulkDeleteRequest;
import com.unichem.inventory.dto.Dtos.ClearResultDto;
import com.unichem.inventory.dto.Dtos.ConsumablePageDto;
import com.unichem.inventory.dto.Dtos.DataQualityResponseDto;
import com.unichem.inventory.dto.Dtos.ConsumablesSummaryResponseDto;
import com.unichem.inventory.dto.Dtos.ExpiryMonitoringPageDto;
import com.unichem.inventory.dto.Dtos.ExpiryMonitoringSummaryResponseDto;
import com.unichem.inventory.dto.Dtos.ImportResult;
import com.unichem.inventory.dto.Dtos.InventoryAgingSummaryResponseDto;
import com.unichem.inventory.dto.Dtos.InventoryPageDto;
import com.unichem.inventory.dto.Dtos.InventoryCategorySummaryResponseDto;
import com.unichem.inventory.dto.Dtos.InventoryRecordCountsDto;
import com.unichem.inventory.dto.Dtos.InventoryRequest;
import com.unichem.inventory.dto.Dtos.StockStatusSummaryResponseDto;
import com.unichem.inventory.service.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.EmptyFileException;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException;
import org.apache.poi.openxml4j.exceptions.OLE2NotOfficeXmlFileException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionTimedOutException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

@RestController
@RequestMapping("/api/inventory")
@RequiredArgsConstructor
@Slf4j
public class InventoryController {
    private final InventoryService inventory;
    private final ImportService importer;
    private final ExportService export;

    private static final ExecutorService IMPORT_EXECUTOR = Executors.newFixedThreadPool(
            Math.max(2, Runtime.getRuntime().availableProcessors() / 2),
            r -> {
                Thread t = new Thread(r, "inventory-import-worker");
                t.setDaemon(true);
                return t;
            }
    );

    static InventoryService.Filter filter(String bu, String plant, String cat, String status, String dept, String loc, String q, Double minValue, LocalDate from, LocalDate to) {
        return new InventoryService.Filter(bu, plant, cat, status, dept, loc, q, minValue, from, to);
    }

    static InventoryService.Filter filter(String bu, String plant, String cat, String status, String dept, String loc, String q, Double minValue) {
        return new InventoryService.Filter(bu, plant, cat, status, dept, loc, q, minValue, null, null);
    }

    private static String pick(String primary, String alias) {
        return (primary != null && !primary.isBlank()) ? primary : alias;
    }

    @GetMapping @PreAuthorize("hasAuthority('view.inventory')")
    public List<CalcItem> list(@RequestParam(required = false) String bu,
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
                               @RequestParam(required = false) LocalDate to,
                               @RequestParam(required = false) String lens,
                               @RequestParam(required = false) String bucket,
                               @RequestParam(required = false) String band,
                               @RequestParam(required = false) String shelfLifeBand) {
        String resolvedBu = inventory.resolveBu(bu, businessUnitId);
        List<CalcItem> items = inventory.calculated(filter(
                resolvedBu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        ));
        String rawBand = pick(band, shelfLifeBand);
        boolean hasLens = lens != null && !lens.isBlank() && !"All".equalsIgnoreCase(lens.trim());
        boolean hasBucket = bucket != null && !bucket.isBlank() && !"All".equalsIgnoreCase(bucket.trim());
        boolean hasBand = rawBand != null && !rawBand.isBlank();
        if (!hasLens && !hasBucket && !hasBand) {
            return items;
        }
        var thresholds = inventory.thresholds();
        var stream = items.stream();
        if (hasLens || hasBucket) {
            String normLens = InventoryService.normalizeAgingLens(lens);
            String normBucket = InventoryService.normalizeAgingBucket(bucket);
            stream = stream
                    .filter(x -> x.age() != null)
                    .filter(x -> InventoryService.matchesAgingLens(x, normLens, thresholds))
                    .filter(x -> InventoryService.matchesAgingBucket(x, normBucket, thresholds.agingDays()));
        }
        if (hasBand) {
            String normBand = InventoryService.normalizeExpiryBand(rawBand, thresholds.expiryDays());
            stream = stream
                    .filter(x -> x.rsl() != null && x.rsl() <= thresholds.expiryDays())
                    .filter(x -> InventoryService.matchesExpiryBand(x, normBand, thresholds.expiryDays(), null));
        }
        return stream.toList();
    }

    /** backward-compatible 10-arg overload used by unit tests */
    public List<CalcItem> list(String bu, String plant, String cat, String status, String dept, String loc, String q, Double minValue, LocalDate from, LocalDate to) {
        return inventory.calculated(filter(bu, plant, cat, status, dept, loc, q, minValue, from, to));
    }

    /** Server-side pagination for large inventories. Totals are computed on the backend, never from the returned page. */
    @GetMapping("/page") @PreAuthorize("hasAuthority('view.inventory')")
    public InventoryPageDto<CalcItem> page(@RequestParam(name = "bu", required = false) String bu,
                                           @RequestParam(name = "businessUnitId", required = false) Long businessUnitId,
                                           @RequestParam(name = "plant", required = false) String plant,
                                           @RequestParam(name = "cat", required = false) String cat,
                                           @RequestParam(name = "category", required = false) String category,
                                           @RequestParam(name = "status", required = false) String status,
                                           @RequestParam(name = "stockStatus", required = false) String stockStatus,
                                           @RequestParam(name = "dept", required = false) String dept,
                                           @RequestParam(name = "department", required = false) String department,
                                           @RequestParam(name = "loc", required = false) String loc,
                                           @RequestParam(name = "q", required = false) String q,
                                           @RequestParam(name = "search", required = false) String search,
                                           @RequestParam(name = "minValue", required = false) Double minValue,
                                           @RequestParam(name = "from", required = false) LocalDate from,
                                           @RequestParam(name = "to", required = false) LocalDate to,
                                           @RequestParam(name = "lens", required = false) String lens,
                                           @RequestParam(name = "bucket", required = false) String bucket,
                                           @RequestParam(name = "band", required = false) String band,
                                           @RequestParam(name = "shelfLifeBand", required = false) String shelfLifeBand,
                                           @RequestParam(name = "page", defaultValue = "0") int page,
                                           @RequestParam(name = "size", defaultValue = "25") int size) {
        List<CalcItem> items = list(bu, businessUnitId, plant, cat, category, status, stockStatus, dept, department,
                loc, q, search, minValue, from, to, lens, bucket, band, shelfLifeBand);
        int safePage = Math.max(0, page);
        int safeSize = Math.max(1, Math.min(size, 1000));
        int total = items.size();
        int fromIndex = Math.min(total, safePage * safeSize);
        int toIndex = Math.min(total, fromIndex + safeSize);
        long materials = items.stream().map(CalcItem::code).filter(c -> c != null && !c.isBlank()).distinct().count();
        long batches = items.stream().map(CalcItem::itemKey).filter(k -> k != null && !k.isBlank()).distinct().count();
        return new InventoryPageDto<>(items.subList(fromIndex, toIndex), total, safePage, safeSize,
                (int) Math.ceil((double) total / safeSize), materials, batches);
    }

    @GetMapping({"/category-summary", "/summary"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<InventoryCategorySummaryResponseDto> categorySummary(
            @RequestParam(required = false) String bu,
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
        return ResponseEntity.ok(inventory.categorySummary(filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        )));
    }

    @GetMapping({"/stock-status-summary", "/status-summary"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<StockStatusSummaryResponseDto> stockStatusSummary(
            @RequestParam(required = false) String bu,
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
        return ResponseEntity.ok(inventory.stockStatusSummary(filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        )));
    }

    @GetMapping({"/aging-summary", "/aging"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<InventoryAgingSummaryResponseDto> agingSummary(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String lens,
            @RequestParam(required = false) String bucket,
            @RequestParam(defaultValue = "true") boolean defaultOver180,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return ResponseEntity.ok(inventory.agingSummary(
                filter(
                        bu,
                        plant,
                        pick(cat, category),
                        pick(status, stockStatus),
                        pick(dept, department),
                        loc,
                        pick(q, search),
                        minValue,
                        from,
                        to
                ),
                lens,
                bucket,
                defaultOver180,
                page,
                size
        ));
    }

    @GetMapping("/aging/details") @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<AgingDetailPageDto> agingDetails(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String lens,
            @RequestParam(required = false) String bucket,
            @RequestParam(defaultValue = "true") boolean defaultOver180,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return ResponseEntity.ok(inventory.agingDetailsPage(
                filter(
                        bu,
                        plant,
                        pick(cat, category),
                        pick(status, stockStatus),
                        pick(dept, department),
                        loc,
                        pick(q, search),
                        minValue,
                        from,
                        to
                ),
                lens,
                bucket,
                defaultOver180,
                page,
                size
        ));
    }

    @GetMapping("/aging/export/csv") @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportAgingCsv(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String lens,
            @RequestParam(required = false) String bucket,
            @RequestParam(defaultValue = "true") boolean defaultOver180) {
        InventoryService.Filter f = filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        );
        return csv(export.agingCsv(f, lens, bucket, defaultOver180), "Unichem_Aged_Inventory_" + LocalDate.now() + ".csv");
    }

    @GetMapping({"/expiry-summary", "/expiry"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<ExpiryMonitoringSummaryResponseDto> expirySummary(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String band,
            @RequestParam(required = false) String shelfLifeBand,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return ResponseEntity.ok(inventory.expirySummary(
                filter(
                        bu,
                        plant,
                        pick(cat, category),
                        pick(status, stockStatus),
                        pick(dept, department),
                        loc,
                        pick(q, search),
                        minValue,
                        from,
                        to
                ),
                pick(band, shelfLifeBand),
                page,
                size
        ));
    }

    @GetMapping({"/expiry/details", "/expiry/monitoring"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<ExpiryMonitoringPageDto> expiryDetails(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String band,
            @RequestParam(required = false) String shelfLifeBand,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        return ResponseEntity.ok(inventory.expiryMonitoringPage(
                filter(
                        bu,
                        plant,
                        pick(cat, category),
                        pick(status, stockStatus),
                        pick(dept, department),
                        loc,
                        pick(q, search),
                        minValue,
                        from,
                        to
                ),
                pick(band, shelfLifeBand),
                page,
                size
        ));
    }

    @GetMapping("/expiry/export/csv") @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportExpiryCsv(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String band,
            @RequestParam(required = false) String shelfLifeBand) {
        InventoryService.Filter f = filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        );
        return csv(export.expiryCsv(f, pick(band, shelfLifeBand)), "Unichem_Expiry_Monitoring_" + LocalDate.now() + ".csv");
    }

    @GetMapping({"/consumables-summary", "/consumables"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<ConsumablesSummaryResponseDto> consumablesSummary(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) Double minv,
            @RequestParam(required = false) Double minValueThousand,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String cs,
            @RequestParam(required = false) String consStatus,
            @RequestParam(required = false) String vb,
            @RequestParam(required = false) String valueBand,
            @RequestParam(required = false) String abc,
            @RequestParam(required = false) String abcClass,
            @RequestParam(required = false) String top,
            @RequestParam(required = false) String show,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String sortBy,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        String effectiveDept = pick(dept, department);
        Double effectiveMinThousand = minv != null ? minv : minValueThousand;
        return ResponseEntity.ok(inventory.consumablesSummary(
                filter(
                        bu,
                        plant,
                        pick(cat, category),
                        pick(status, stockStatus),
                        effectiveDept,
                        loc,
                        pick(q, search),
                        minValue,
                        from,
                        to
                ),
                effectiveDept,
                pick(cs, consStatus),
                pick(vb, valueBand),
                effectiveMinThousand,
                pick(abc, abcClass),
                pick(top, show),
                pick(sort, sortBy),
                page,
                size
        ));
    }

    @GetMapping({"/consumables/items", "/consumables/details"}) @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<ConsumablePageDto> consumablesItems(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) Double minv,
            @RequestParam(required = false) Double minValueThousand,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String cs,
            @RequestParam(required = false) String consStatus,
            @RequestParam(required = false) String vb,
            @RequestParam(required = false) String valueBand,
            @RequestParam(required = false) String abc,
            @RequestParam(required = false) String abcClass,
            @RequestParam(required = false) String top,
            @RequestParam(required = false) String show,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String sortBy,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        String effectiveDept = pick(dept, department);
        Double effectiveMinThousand = minv != null ? minv : minValueThousand;
        return ResponseEntity.ok(inventory.consumablesPage(
                filter(
                        bu,
                        plant,
                        pick(cat, category),
                        pick(status, stockStatus),
                        effectiveDept,
                        loc,
                        pick(q, search),
                        minValue,
                        from,
                        to
                ),
                effectiveDept,
                pick(cs, consStatus),
                pick(vb, valueBand),
                effectiveMinThousand,
                pick(abc, abcClass),
                pick(top, show),
                pick(sort, sortBy),
                page,
                size
        ));
    }

    @GetMapping("/consumables/export/csv") @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportConsumablesCsv(
            @RequestParam(required = false) String bu,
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
            @RequestParam(required = false) Double minv,
            @RequestParam(required = false) Double minValueThousand,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String cs,
            @RequestParam(required = false) String consStatus,
            @RequestParam(required = false) String vb,
            @RequestParam(required = false) String valueBand,
            @RequestParam(required = false) String abc,
            @RequestParam(required = false) String abcClass,
            @RequestParam(required = false) String top,
            @RequestParam(required = false) String show,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) String sortBy) {
        String effectiveDept = pick(dept, department);
        Double effectiveMinThousand = minv != null ? minv : minValueThousand;
        InventoryService.Filter f = filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                effectiveDept,
                loc,
                pick(q, search),
                minValue,
                from,
                to
        );
        return csv(
                export.consumablesCsv(
                        f,
                        effectiveDept,
                        pick(cs, consStatus),
                        pick(vb, valueBand),
                        effectiveMinThousand,
                        pick(abc, abcClass),
                        pick(top, show),
                        pick(sort, sortBy)
                ),
                "Unichem_Consumables_" + LocalDate.now() + ".csv"
        );
    }

    @GetMapping("/counts") @PreAuthorize("hasAuthority('view.inventory')")
    public ResponseEntity<InventoryRecordCountsDto> recordCounts(
            @RequestParam(required = false) String bu,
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
        return ResponseEntity.ok(inventory.recordCounts(filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        )));
    }

    @GetMapping("/{id}") @PreAuthorize("hasAuthority('view.inventory')")
    public CalcItem one(@PathVariable Long id) { return inventory.one(id); }

    @PostMapping @PreAuthorize("hasAuthority('data.edit')")
    public CalcItem create(@Valid @RequestBody InventoryRequest r) { return inventory.create(r); }

    @PutMapping("/{id}") @PreAuthorize("hasAuthority('data.edit')")
    public CalcItem update(@PathVariable Long id, @Valid @RequestBody InventoryRequest r) { return inventory.update(id, r); }

    @DeleteMapping("/{id}") @PreAuthorize("hasAuthority('data.edit')")
    public void delete(@PathVariable Long id) { inventory.delete(id); }

    /** Data Entry & Quality: one payload for the summary cards, exception list and approval log. */
    @GetMapping("/data-quality") @PreAuthorize("hasAnyAuthority('data.edit','data.approve')")
    public DataQualityResponseDto dataQuality() { return inventory.dataQuality(); }

    @PostMapping("/data-issues/approve") @PreAuthorize("hasAuthority('data.approve')")
    public DataQualityResponseDto approveIssues(@Valid @RequestBody ApproveIssuesRequest r) {
        return inventory.approveIssues(r.ids(), r.reason());
    }

    /** Legacy bulk delete; the frontend must pass the explicit typed confirmation. */
    @DeleteMapping @PreAuthorize("hasAnyAuthority('data.clear','data.clear.bu')")
    public ClearResultDto clearAll(@RequestParam(name = "confirm", required = false) String confirm) {
        return new ClearResultDto(inventory.deleteAllData(confirm));
    }

    /** Explicit-confirmation bulk delete used by the Data Entry & Quality screen. */
    @DeleteMapping("/all") @PreAuthorize("hasAnyAuthority('data.clear','data.clear.bu')")
    public ClearResultDto clearAllConfirmed(@Valid @RequestBody BulkDeleteRequest request) {
        return new ClearResultDto(inventory.deleteAllData(request.confirmation()));
    }

    @GetMapping("/data-issues") @PreAuthorize("hasAnyAuthority('data.edit','data.approve')")
    public List<Map<String, Object>> issues() { return inventory.dataIssues(); }

    /** preview=true validates without saving; preview=false commits. */
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAuthority('import.data')")
    public ResponseEntity<?> importFile(@RequestParam(value = "file", required = false) MultipartFile file,
                                        @RequestParam(name = "format", defaultValue = "AUTO") String format,
                                        @RequestParam(name = "mode", defaultValue = "upsert") String mode,
                                        @RequestParam(name = "asOf", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
                                        @RequestParam(name = "preview", defaultValue = "true") boolean preview) {
        CompletableFuture<ImportResult> future = null;
        try {
            if (file == null || file.isEmpty()) {
                return buildErrorResponse(HttpStatus.BAD_REQUEST, "Please select a non-empty Excel or CSV file to import.");
            }
            byte[] fileBytes = file.getBytes();
            String originalFilename = file.getOriginalFilename();
            SecurityContext securityContext = SecurityContextHolder.getContext();

            future = CompletableFuture.supplyAsync(() -> {
                SecurityContext previous = SecurityContextHolder.getContext();
                try {
                    SecurityContextHolder.setContext(securityContext);
                    return importer.runBytes(fileBytes, originalFilename, format, mode, asOf, !preview);
                } catch (Exception e) {
                    throw new CompletionException(e);
                } finally {
                    SecurityContextHolder.setContext(previous);
                }
            }, IMPORT_EXECUTOR);

            ImportResult result = future.get(ImportService.IMPORT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return ResponseEntity.ok(result);
        } catch (TimeoutException te) {
            if (future != null) {
                future.cancel(true);
            }
            String msg = "Inventory import timed out after " + ImportService.IMPORT_TIMEOUT_SECONDS + " seconds. The file may be too large or the database is busy.";
            log.error("Timeout during /api/inventory/import for file {}: {}", file != null ? file.getOriginalFilename() : "unknown", msg, te);
            return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR, msg);
        } catch (Throwable ex) {
            Throwable cause = unwrap(ex);
            log.error("Error during /api/inventory/import for file {}: {}",
                    file != null ? file.getOriginalFilename() : "unknown", cause.getMessage(), cause);

            if (cause instanceof AccessDeniedException) {
                return buildErrorResponse(HttpStatus.FORBIDDEN,
                        cause.getMessage() != null ? cause.getMessage() : "Access denied for inventory import.");
            }
            if (cause instanceof IllegalArgumentException
                    || cause instanceof InvalidFormatException
                    || cause instanceof NotOfficeXmlFileException
                    || cause instanceof OLE2NotOfficeXmlFileException
                    || cause instanceof EmptyFileException
                    || cause instanceof EncryptedDocumentException
                    || cause instanceof MultipartException) {
                String msg = cause.getMessage() != null && !cause.getMessage().isBlank()
                        ? cause.getMessage()
                        : "Invalid inventory import file or format.";
                return buildErrorResponse(HttpStatus.BAD_REQUEST, msg);
            }
            if (cause instanceof DataIntegrityViolationException dive) {
                String specific = dive.getMostSpecificCause() != null ? dive.getMostSpecificCause().getMessage() : dive.getMessage();
                String msg = "Database constraint violation during import: " + (specific != null ? specific.split("\n")[0] : "invalid data");
                return buildErrorResponse(HttpStatus.BAD_REQUEST, msg);
            }
            if (cause instanceof TransactionTimedOutException) {
                return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR,
                        "Database transaction timed out after " + ImportService.IMPORT_TIMEOUT_SECONDS + " seconds.");
            }
            String msg = cause.getMessage() != null && !cause.getMessage().isBlank()
                    ? cause.getMessage()
                    : "Unexpected error during inventory import (" + cause.getClass().getSimpleName() + ")";
            return buildErrorResponse(HttpStatus.INTERNAL_SERVER_ERROR, msg);
        }
    }

    private static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while ((cur instanceof ExecutionException || cur instanceof CompletionException) && cur.getCause() != null) {
            cur = cur.getCause();
        }
        return cur;
    }

    private static ResponseEntity<Map<String, Object>> buildErrorResponse(HttpStatus status, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("status", status.value());
        body.put("error", status.getReasonPhrase());
        body.put("title", status.getReasonPhrase());
        body.put("message", message);
        body.put("detail", message);
        return ResponseEntity.status(status).body(body);
    }

    @GetMapping("/export") @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportXlsx(@RequestParam(required = false) String bu,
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
                                             @RequestParam(required = false) Double minv,
                                             @RequestParam(required = false) Double minValueThousand,
                                             @RequestParam(required = false) LocalDate from,
                                             @RequestParam(required = false) LocalDate to,
                                             @RequestParam(required = false) String lens,
                                             @RequestParam(required = false) String bucket,
                                             @RequestParam(required = false) Boolean defaultOver180,
                                             @RequestParam(required = false) String band,
                                             @RequestParam(required = false) String shelfLifeBand,
                                             @RequestParam(required = false) Boolean expiryScope,
                                             @RequestParam(required = false) String cs,
                                             @RequestParam(required = false) String consStatus,
                                             @RequestParam(required = false) String vb,
                                             @RequestParam(required = false) String valueBand,
                                             @RequestParam(required = false) String abc,
                                             @RequestParam(required = false) String abcClass,
                                             @RequestParam(required = false) String top,
                                             @RequestParam(required = false) String show,
                                             @RequestParam(required = false) String sort,
                                             @RequestParam(required = false) String sortBy,
                                             @RequestParam(defaultValue = "xlsx") String format) {
        InventoryService.Filter f = filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        );
        String effectiveBand = pick(band, shelfLifeBand);
        String effectiveCs = pick(cs, consStatus);
        String effectiveVb = pick(vb, valueBand);
        Double effectiveMinThousand = minv != null ? minv : minValueThousand;
        String effectiveAbc = pick(abc, abcClass);
        String effectiveTop = pick(top, show);
        String effectiveSort = pick(sort, sortBy);
        if ("csv".equalsIgnoreCase(format)) {
            return csv(
                    export.inventoryCsv(f, lens, bucket, defaultOver180, effectiveBand, expiryScope,
                            effectiveCs, effectiveVb, effectiveMinThousand, effectiveAbc, effectiveTop, effectiveSort),
                    "Unichem_Inventory_" + LocalDate.now() + ".csv"
            );
        }
        return xlsx(
                export.inventory(f, lens, bucket, defaultOver180, effectiveBand, expiryScope,
                        effectiveCs, effectiveVb, effectiveMinThousand, effectiveAbc, effectiveTop, effectiveSort),
                "Unichem_Inventory_" + LocalDate.now() + ".xlsx"
        );
    }

    /** backward-compatible 4-arg overload */
    public ResponseEntity<byte[]> exportXlsx(String bu, String plant, String cat, String q) {
        return xlsx(export.inventory(filter(bu, plant, cat, null, null, null, q, null)), "Unichem_Inventory_" + LocalDate.now() + ".xlsx");
    }

    @GetMapping("/export/csv") @PreAuthorize("hasAuthority('export.data')")
    public ResponseEntity<byte[]> exportCsv(@RequestParam(required = false) String bu,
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
                                            @RequestParam(required = false) Double minv,
                                            @RequestParam(required = false) Double minValueThousand,
                                            @RequestParam(required = false) LocalDate from,
                                            @RequestParam(required = false) LocalDate to,
                                            @RequestParam(required = false) String lens,
                                            @RequestParam(required = false) String bucket,
                                            @RequestParam(required = false) Boolean defaultOver180,
                                            @RequestParam(required = false) String band,
                                            @RequestParam(required = false) String shelfLifeBand,
                                            @RequestParam(required = false) Boolean expiryScope,
                                            @RequestParam(required = false) String cs,
                                            @RequestParam(required = false) String consStatus,
                                            @RequestParam(required = false) String vb,
                                            @RequestParam(required = false) String valueBand,
                                            @RequestParam(required = false) String abc,
                                            @RequestParam(required = false) String abcClass,
                                            @RequestParam(required = false) String top,
                                            @RequestParam(required = false) String show,
                                            @RequestParam(required = false) String sort,
                                            @RequestParam(required = false) String sortBy) {
        InventoryService.Filter f = filter(
                bu,
                plant,
                pick(cat, category),
                pick(status, stockStatus),
                pick(dept, department),
                loc,
                pick(q, search),
                minValue,
                from,
                to
        );
        return csv(
                export.inventoryCsv(
                        f,
                        lens,
                        bucket,
                        defaultOver180,
                        pick(band, shelfLifeBand),
                        expiryScope,
                        pick(cs, consStatus),
                        pick(vb, valueBand),
                        minv != null ? minv : minValueThousand,
                        pick(abc, abcClass),
                        pick(top, show),
                        pick(sort, sortBy)
                ),
                "Unichem_Inventory_" + LocalDate.now() + ".csv"
        );
    }

    @GetMapping("/template/columns") @PreAuthorize("hasAnyAuthority('import.data','export.data')")
    public Map<String, List<String>> templateColumns() {
        return Map.of("sap", ImportService.SAP_COLUMNS, "app", ImportService.APP_COLUMNS);
    }

    @GetMapping("/template/{kind}") @PreAuthorize("hasAnyAuthority('import.data','export.data')")
    public ResponseEntity<byte[]> template(@PathVariable String kind, @RequestParam(defaultValue = "xlsx") String format) {
        if ("csv".equalsIgnoreCase(format)) {
            return csv(export.templateCsv(kind), "sap".equals(kind) ? "Unichem_SAP_Stock_Template.csv" : "Unichem_Inventory_Template.csv");
        }
        return xlsx(export.template(kind), "sap".equals(kind) ? "Unichem_SAP_Stock_Template.xlsx" : "Unichem_Inventory_Template.xlsx");
    }

    static ResponseEntity<byte[]> xlsx(byte[] data, String name) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")).body(data);
    }

    static ResponseEntity<byte[]> csv(byte[] data, String name) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8")).body(data);
    }
}
