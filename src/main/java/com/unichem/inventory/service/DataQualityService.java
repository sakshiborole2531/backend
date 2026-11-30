package com.unichem.inventory.service;

import com.unichem.inventory.domain.DataQualityException;
import com.unichem.inventory.domain.ExceptionApproval;
import com.unichem.inventory.domain.ImportHistory;
import com.unichem.inventory.domain.ImportSource;
import com.unichem.inventory.domain.InventoryItem;
import com.unichem.inventory.domain.SyncLog;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.repo.DataQualityExceptionRepository;
import com.unichem.inventory.repo.ExceptionApprovalRepository;
import com.unichem.inventory.repo.ImportHistoryRepository;
import com.unichem.inventory.repo.ImportSourceRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import com.unichem.inventory.repo.SyncLogRepository;
import com.unichem.inventory.web.NotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.unichem.inventory.domain.Constants.SHELF_TYPES;

/** Data Entry & Quality: dynamic summary, persisted exceptions, approvals and import metadata. */
@Service
@Slf4j
@RequiredArgsConstructor
public class DataQualityService {
    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_RESOLVED = "RESOLVED";
    private static final DateTimeFormatter ISO_DATE_TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final Map<String, String> EXCEPTION_DESCRIPTIONS = Map.ofEntries(
            Map.entry("GR_POSTING_DATE_MISSING", "GR Posting Date missing — age cannot be computed"),
            Map.entry("UNIT_COST_MISSING", "Unit cost missing / zero — value cannot be computed"),
            Map.entry("PLANT_NOT_IN_MASTER", "Plant not in plant master"),
            Map.entry("SLED_BBD_MISSING", "SLED/BBD missing — expiry cannot be monitored"),
            Map.entry("ZERO_STOCK_QUANTITY", "Zero stock quantity"),
            Map.entry("SLED_BBD_BEFORE_MFG", "SLED/BBD earlier than Date of Manufacture"));

    private final InventoryItemRepository inventoryRepo;
    private final DataQualityExceptionRepository exceptions;
    private final ExceptionApprovalRepository approvals;
    private final ImportSourceRepository importSources;
    private final ImportHistoryRepository importHistory;
    private final SyncLogRepository syncLogs;
    private final CalcService calc;
    private final SettingsService settings;
    private final CurrentUserService current;
    private final MasterLookup lookup;
    private final AuditService audit;

    private record Detected(Long inventoryId, String buCode, String plant, String code, String batch,
                            String source, String sourceFile, Long importId, String type, String message,
                            String dedupeKey) {}

    // ------------------------------------------------------------------ detection

    /** Applies the existing data-quality rules to current inventory rows. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> detectedIssues() {
        return detect(latestSourceLabel(), latestSourceFile(), latestImportId()).stream()
                .map(d -> Map.<String, Object>of(
                        "id", d.inventoryId(),
                        "code", d.code(),
                        "batch", d.batch(),
                        "plant", d.plant(),
                        "issue", d.message(),
                        "exceptionType", d.type()))
                .toList();
    }

    private List<Detected> detect(String source, String sourceFile, Long importId) {
        return detect(inventoryRepo.findAll(), source, sourceFile, importId);
    }

    private List<Detected> detect(List<InventoryItem> items, String source, String sourceFile, Long importId) {
        MasterLookup.Ctx ctx = lookup.ctx();
        var thresholds = settings.thresholds();
        List<Detected> out = new ArrayList<>();

        for (InventoryItem item : items) {
            CalcItem x = calc.calc(item, thresholds, ctx);
            List<TypedMessage> messages = new ArrayList<>();
            if (x.unitCost() == 0) messages.add(rule("UNIT_COST_MISSING", "Unit cost missing / zero — value cannot be computed"));
            if (x.receiptDate() == null && x.lyingSince() == null) messages.add(rule("GR_POSTING_DATE_MISSING", "GR Posting Date missing — age cannot be computed"));
            if (x.matType() != null && SHELF_TYPES.contains(x.matType()) && x.expiryDate() == null)
                messages.add(rule("SLED_BBD_MISSING", "SLED/BBD missing — expiry cannot be monitored"));
            if (x.qty() <= 0) messages.add(rule("ZERO_STOCK_QUANTITY", "Zero stock quantity"));
            if (x.mfgDate() != null && x.expiryDate() != null && x.expiryDate().isBefore(x.mfgDate()))
                messages.add(rule("SLED_BBD_BEFORE_MFG", "SLED/BBD earlier than Date of Manufacture"));
            if (ctx.plant(item.getPlant()).isEmpty())
                messages.add(rule("PLANT_NOT_IN_MASTER", "Plant not in plant master"));

            for (TypedMessage tm : messages) {
                String scope = importId == null ? "MANUAL" : "IMPORT-" + importId;
                String key = scope + "|" + item.getId() + "|" + tm.type();
                out.add(new Detected(item.getId(), item.getBuCode(), item.getPlant(), item.getCode(),
                        item.getBatch() == null ? "" : item.getBatch(), source, sourceFile, importId,
                        tm.type(), tm.message(), key));
            }
        }
        return out;
    }

    private static TypedMessage rule(String type, String message) { return new TypedMessage(type, message); }
    private record TypedMessage(String type, String message) {}

    /** Upserts detected exceptions and closes OPEN rows that no longer apply. */
    @Transactional
    public int syncExceptions() {
        return syncExceptions(latestSourceLabel(), latestSourceFile(), latestImportId());
    }

    private int syncExceptions(String source, String sourceFile, Long importId) {
        return syncDetected(detect(source, sourceFile, importId), null);
    }

    /** Recalculates exceptions for one inventory row after a manual add/edit. */
    @Transactional
    public void syncInventoryItem(Long inventoryId) {
        if (inventoryId == null) return;
        InventoryItem item = inventoryRepo.findById(inventoryId).orElse(null);
        if (item == null) {
            resolveExceptionsForInventory(inventoryId);
            return;
        }
        List<Detected> detected = detect(List.of(item), latestSourceLabel(), latestSourceFile(), latestImportId());
        syncDetected(detected, Set.of(inventoryId));
        log.debug("Refreshed data-quality exceptions for inventory record {}", inventoryId);
    }

    /** Closes active exceptions for a deleted inventory row without touching approval history. */
    @Transactional
    public void resolveExceptionsForInventory(Long inventoryId) {
        if (inventoryId == null) return;
        syncDetected(List.of(), Set.of(inventoryId));
    }

    private int syncDetected(List<Detected> detected, Set<Long> inventoryScope) {
        Set<String> currentKeys = detected.stream().map(Detected::dedupeKey).collect(Collectors.toSet());
        Map<String, DataQualityException> byKey = exceptions.findAll().stream()
                .collect(Collectors.toMap(DataQualityException::getDedupeKey, Function.identity(), (a, b) -> a));

        List<DataQualityException> changed = new ArrayList<>();
        int created = 0;
        for (Detected d : detected) {
            DataQualityException e = byKey.get(d.dedupeKey());
            if (e == null) {
                e = newException(d);
                changed.add(e);
                created++;
                continue;
            }
            if (STATUS_OPEN.equals(e.getStatus()) && refreshOpen(e, d)) changed.add(e);
            if (STATUS_RESOLVED.equals(e.getStatus())) {
                e.setPreviousStatus(STATUS_RESOLVED);
                e.setStatus(STATUS_OPEN);
                e.setApprovedAt(null);
                e.setApprovedBy(null);
                e.setApprovalReason(null);
                e.setUpdatedAt(OffsetDateTime.now());
                changed.add(e);
                audit.log("Data exception reopened", e.getId() + " · " + e.getExceptionMessage(),
                        "data_quality_exception", String.valueOf(e.getId()), null);
            }
        }

        for (DataQualityException e : exceptions.findAll()) {
            if (inventoryScope != null && !inventoryScope.contains(e.getInventoryId())) continue;
            if (STATUS_OPEN.equals(e.getStatus()) && !currentKeys.contains(e.getDedupeKey())) {
                e.setPreviousStatus(STATUS_OPEN);
                e.setStatus(STATUS_RESOLVED);
                e.setUpdatedAt(OffsetDateTime.now());
                changed.add(e);
            }
        }

        if (!changed.isEmpty()) exceptions.saveAll(changed);
        return created;
    }

    private DataQualityException newException(Detected d) {
        DataQualityException e = new DataQualityException();
        e.setInventoryId(d.inventoryId());
        e.setDedupeKey(d.dedupeKey());
        e.setBuCode(d.buCode());
        e.setPlant(d.plant());
        e.setCode(d.code());
        e.setBatch(d.batch());
        e.setSource(d.source());
        e.setSourceFile(d.sourceFile());
        e.setImportId(d.importId());
        e.setExceptionType(d.type());
        e.setExceptionMessage(d.message());
        e.setStatus(STATUS_OPEN);
        e.setCreatedAt(OffsetDateTime.now());
        e.setUpdatedAt(OffsetDateTime.now());
        return e;
    }

    /** Keeps an OPEN row in step with source data; returns true when anything changed. */
    private boolean refreshOpen(DataQualityException e, Detected d) {
        boolean changed = false;
        changed |= setIfChanged(e::setBuCode, e.getBuCode(), d.buCode());
        changed |= setIfChanged(e::setPlant, e.getPlant(), d.plant());
        changed |= setIfChanged(e::setCode, e.getCode(), d.code());
        changed |= setIfChanged(e::setBatch, e.getBatch(), d.batch());
        changed |= setIfChanged(e::setSource, e.getSource(), d.source());
        changed |= setIfChanged(e::setSourceFile, e.getSourceFile(), d.sourceFile());
        changed |= setIfChanged(e::setExceptionMessage, e.getExceptionMessage(), d.message());
        if (changed) e.setUpdatedAt(OffsetDateTime.now());
        return changed;
    }

    private static <T> boolean setIfChanged(java.util.function.Consumer<T> setter, T oldValue, T newValue) {
        if (java.util.Objects.equals(oldValue, newValue)) return false;
        setter.accept(newValue);
        return true;
    }

    // ------------------------------------------------------------------ summary

    @Transactional
    public DataQualitySummaryDto summary() {
        syncExceptions();
        List<InventoryItem> scoped = scopedInventory();
        List<DataQualityException> visible = visibleExceptions();
        List<DataQualityException> open = visible.stream()
                .filter(e -> STATUS_OPEN.equals(e.getStatus())).toList();
        List<DataQualityException> clearedRows = visible.stream()
                .filter(e -> STATUS_APPROVED.equals(e.getStatus())).toList();
        long approvedLots = clearedRows.stream().map(this::lotKey).distinct().count();
        long types = open.stream().map(DataQualityException::getExceptionType).distinct().count();
        long batches = scoped.stream().map(this::lotKey).distinct().count();
        long materials = scoped.stream().map(InventoryItem::getCode).filter(Objects::nonNull).distinct().count();

        ImportSource latest = latestImportSource();
        ImportHistory history = latestImportHistory();
        String source = latest != null ? latest.getSource()
                : (history != null ? history.getImportType() : settings.get("sync.source", ""));
        String fileName = latest != null ? latest.getFileName()
                : (history != null ? history.getFileName() : legacyFileName(source));
        String importType = latest != null ? latest.getImportType() : (history != null ? history.getImportType() : null);
        String importStatus = history != null && !blank(history.getStatus()) ? history.getStatus()
                : (latest != null && !blank(latest.getStatus()) ? latest.getStatus() : "NONE");
        OffsetDateTime syncAt = lastSyncTime(latest, history);
        String display = blank(source) ? "No import yet" : displaySource(source, fileName);
        long recordsImported = latest != null ? latest.getRecordsImported()
                : (history != null ? history.getSuccessfulRecords() : 0L);
        long exceptionsGenerated = latest == null ? 0 : latest.getExceptionsGenerated();

        return new DataQualitySummaryDto(scoped.size(), batches, open.size(), types, approvedLots, display,
                fileName, importType, iso(syncAt), recordsImported, exceptionsGenerated,
                scoped.size(), materials, open.size(), clearedRows.size(), approvedLots,
                fileName, importStatus, iso(syncAt));
    }

    /** Exception counts grouped by type for the summary table; detection rules come from the shared detector. */
    @Transactional
    public List<ExceptionSummaryDto> exceptionSummary() {
        syncExceptions();
        Map<String, Long> counts = visibleExceptions().stream()
                .filter(e -> STATUS_OPEN.equals(e.getStatus()))
                .collect(Collectors.groupingBy(DataQualityException::getExceptionType, Collectors.counting()));
        List<ExceptionSummaryDto> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : EXCEPTION_DESCRIPTIONS.entrySet()) {
            out.add(new ExceptionSummaryDto(entry.getKey(), entry.getValue(), counts.getOrDefault(entry.getKey(), 0L)));
        }
        counts.forEach((type, count) -> {
            if (!EXCEPTION_DESCRIPTIONS.containsKey(type)) out.add(new ExceptionSummaryDto(type, type, count));
        });
        return out;
    }

    /** Latest real import information, sourced from the existing import history/sync tables. */
    @Transactional(readOnly = true)
    public DataSourceDto dataSource() {
        ImportSource latest = latestImportSource();
        ImportHistory history = latestImportHistory();
        String fileName = history != null && !blank(history.getFileName()) ? history.getFileName()
                : (latest == null ? null : latest.getFileName());
        String source = latest != null && !blank(latest.getSource()) ? latest.getSource()
                : (history == null ? null : history.getImportType());
        String status = history != null && !blank(history.getStatus()) ? history.getStatus()
                : (latest == null ? "NONE" : latest.getStatus());
        int warnings = history == null ? 0 : Math.max(history.getFailedRecords(), 0);
        return new DataSourceDto(fileName, source, iso(lastSyncTime(latest, history)), status, warnings);
    }

    /** Aggregate payload used by the existing Angular Data Entry & Quality screen. */
    @Transactional
    public DataQualityResponseDto legacyResponse() {
        List<DataIssueDto> issues = visibleExceptions().stream()
                .sorted(java.util.Comparator.comparing(DataQualityException::getCreatedAt,
                        java.util.Comparator.reverseOrder())
                        .thenComparing(DataQualityException::getId, java.util.Comparator.reverseOrder()))
                .map(e -> new DataIssueDto(e.getId(), e.getInventoryId(), e.getId(), e.getCode(), e.getBatch(),
                        e.getPlant(), e.getExceptionMessage(), e.getSource(),
                        STATUS_APPROVED.equals(e.getStatus()), e.getExceptionType(), e.getStatus(),
                        iso(e.getCreatedAt()), iso(e.getApprovedAt())))
                .toList();
        List<ExceptionApprovalDto> log = approvals.findAllByOrderByApprovedAtDesc().stream()
                .filter(a -> inScope(a.getPlant()))
                .map(this::legacyApproval)
                .toList();
        return new DataQualityResponseDto(summary(), issues, log);
    }

    /** Backward-compatible list used by /api/inventory/data-issues. */
    @Transactional
    public List<Map<String, Object>> legacyIssues() {
        ensureExceptionsBackfilled();
        return visibleExceptions().stream().map(e -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("id", e.getId());
            m.put("inventoryId", e.getInventoryId());
            m.put("exceptionId", e.getId());
            m.put("code", e.getCode());
            m.put("batch", e.getBatch());
            m.put("plant", e.getPlant());
            m.put("issue", e.getExceptionMessage());
            m.put("exceptionType", e.getExceptionType());
            m.put("status", e.getStatus());
            m.put("source", nullToEmpty(e.getSource()));
            m.put("createdDate", iso(e.getCreatedAt()));
            return m;
        }).toList();
    }

    // ------------------------------------------------------------------ queries

    @Transactional
    public PagedResponse<ExceptionRecordDto> exceptions(String source, String plant, Boolean showApproved,
                                                        String status, String exceptionType, int page, int size) {
        return exceptions(source, plant, showApproved, status, exceptionType, page, size, null);
    }

    @Transactional
    public PagedResponse<ExceptionRecordDto> exceptions(String source, String plant, Boolean showApproved,
                                                         String status, String exceptionType, int page, int size,
                                                         String sort) {
        syncExceptions();
        Specification<DataQualityException> spec = exceptionSpec(source, plant, showApproved, status, exceptionType);
        Page<DataQualityException> result = exceptions.findAll(spec, pageable(page, size, sort));
        return new PagedResponse<>(result.getContent().stream().map(this::toRecord).toList(),
                result.getTotalElements(), result.getNumber(), result.getSize(), result.getTotalPages());
    }

    @Transactional(readOnly = true)
    public PagedResponse<ExceptionApprovalHistoryDto> approvals(String source, String status, int page, int size) {
        Specification<ExceptionApproval> spec = approvalSpec(source, status);
        Page<ExceptionApproval> result = approvals.findAll(spec, PageRequest.of(
                Math.max(page, 0), Math.min(Math.max(size, 1), 200),
                Sort.by(Sort.Direction.DESC, "approvedAt").and(Sort.by(Sort.Direction.DESC, "id"))));
        return new PagedResponse<>(result.getContent().stream().map(this::toHistory).toList(),
                result.getTotalElements(), result.getNumber(), result.getSize(), result.getTotalPages());
    }

    private Specification<DataQualityException> exceptionSpec(String source, String plant, Boolean showApproved,
                                                              String status, String exceptionType) {
        return (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> p = new ArrayList<>();
            addScope(p, root.get("plant"), cb);
            addFilter(p, root.get("source"), cb, source);
            addFilter(p, root.get("plant"), cb, plant);
            addFilter(p, root.get("exceptionType"), cb, exceptionType);
            if (status != null && !status.isBlank() && !"All".equalsIgnoreCase(status)) {
                addFilter(p, root.get("status"), cb, status);
            } else if (Boolean.TRUE.equals(showApproved)) {
                p.add(root.get("status").in(List.of(STATUS_OPEN, STATUS_APPROVED)));
            } else {
                addFilter(p, root.get("status"), cb, STATUS_OPEN);
            }
            return cb.and(p.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
    }

    private Specification<ExceptionApproval> approvalSpec(String source, String status) {
        return (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> p = new ArrayList<>();
            addScope(p, root.get("plant"), cb);
            addFilter(p, root.get("source"), cb, source);
            addFilter(p, root.get("status"), cb, status);
            return cb.and(p.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
    }

    private void addFilter(List<jakarta.persistence.criteria.Predicate> p,
                           jakarta.persistence.criteria.Path<String> path,
                           jakarta.persistence.criteria.CriteriaBuilder cb, String value) {
        if (value != null && !value.isBlank() && !"All".equalsIgnoreCase(value)) {
            p.add(cb.equal(cb.lower(path), value.trim().toLowerCase()));
        }
    }

    private void addScope(List<jakarta.persistence.criteria.Predicate> p,
                          jakarta.persistence.criteria.Path<String> plantPath,
                          jakarta.persistence.criteria.CriteriaBuilder cb) {
        Set<String> visible = current.visiblePlants();
        if (visible != null && !visible.isEmpty()) p.add(plantPath.in(visible));
    }

    private static PageRequest pageable(int page, int size) {
        return pageable(page, size, null);
    }

    /** Accepts `field,dir` (or `field:dir`) with a whitelist so callers cannot sort by arbitrary columns. */
    private static PageRequest pageable(int page, int size, String sort) {
        Map<String, String> fields = Map.of(
                "code", "code", "batch", "batch", "plant", "plant", "exceptiontype", "exceptionType",
                "status", "status", "createddate", "createdAt", "id", "id", "recordid", "inventoryId");
        Sort.Order order = Sort.Order.desc("createdAt");
        if (sort != null && !sort.isBlank()) {
            String[] parts = sort.split("[,:]", 2);
            String property = fields.get(parts[0].trim().toLowerCase());
            if (property != null) {
                Sort.Direction direction = parts.length > 1 && "asc".equalsIgnoreCase(parts[1].trim())
                        ? Sort.Direction.ASC : Sort.Direction.DESC;
                order = Sort.Order.by(property).with(direction);
            }
        }
        return PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 200),
                Sort.by(order).and(Sort.by(Sort.Direction.DESC, "id")));
    }

    // ------------------------------------------------------------------ approval

    @Transactional
    public ApprovalResultDto approve(ApproveExceptionsRequest request) {
        if (request == null) throw new IllegalArgumentException("Approval request is required");
        return approve(request.exceptionIds(), request.reason());
    }

    /** Shared by the new /api/data-quality endpoint and the existing Angular approve call. */
    @Transactional
    public ApprovalResultDto approve(List<Long> ids, String reason) {
        if (ids == null || ids.isEmpty()) throw new IllegalArgumentException("Select at least one exception");
        LinkedHashSet<Long> unique = new LinkedHashSet<>();
        for (Long id : ids) {
            if (id == null) throw new IllegalArgumentException("Exception id cannot be null");
            unique.add(id);
        }

        Map<Long, DataQualityException> byId = exceptions.findAllById(unique).stream()
                .collect(Collectors.toMap(DataQualityException::getId, Function.identity()));
        List<Long> missing = unique.stream().filter(id -> !byId.containsKey(id)).toList();
        if (!missing.isEmpty()) throw new NotFoundException("Exception(s) not found: " + missing);

        List<Long> ineligible = unique.stream()
                .filter(id -> !STATUS_OPEN.equals(byId.get(id).getStatus()))
                .toList();
        if (!ineligible.isEmpty())
            throw new IllegalArgumentException("Exception(s) are not open and cannot be approved: " + ineligible);

        var user = current.require();
        String actor = blank(user.getName()) ? user.getUsername() : user.getName();
        String why = blank(reason) ? "Approved from Data Entry & Quality" : reason.trim();
        OffsetDateTime now = OffsetDateTime.now();
        List<Long> approvedIds = new ArrayList<>();
        List<DataQualityException> changed = new ArrayList<>();
        List<ExceptionApproval> history = new ArrayList<>();

        for (Long id : unique) {
            DataQualityException e = byId.get(id);
            if (!inScope(e.getPlant())) throw new AccessDeniedException("Exception " + id + " is outside your data access");
            e.setPreviousStatus(STATUS_OPEN);
            e.setStatus(STATUS_APPROVED);
            e.setApprovedAt(now);
            e.setApprovedBy(actor);
            e.setApprovalReason(why);
            e.setUpdatedAt(now);
            changed.add(e);

            ExceptionApproval a = new ExceptionApproval();
            a.setIssueId(id);
            a.setExceptionId(id);
            a.setCode(e.getCode());
            a.setBatch(e.getBatch());
            a.setPlant(e.getPlant());
            a.setException(e.getExceptionMessage());
            a.setExceptionType(e.getExceptionType());
            a.setSource(e.getSource());
            a.setSourceFile(e.getSourceFile());
            a.setReason(why);
            a.setRequester(actor);
            a.setApprover(actor);
            a.setApprovedBy(actor);
            a.setStatus("Approved");
            a.setPreviousStatus(STATUS_OPEN);
            a.setNewStatus("Approved");
            a.setCreatedAt(now);
            a.setCreatedDate(now.toLocalDate());
            a.setApprovedAt(now);
            a.setUpdatedAt(now);
            history.add(a);

            audit.log("Data exception approved", "Exception " + id + " · " + e.getCode() + " / " + e.getBatch()
                            + " · " + e.getPlant() + " · " + STATUS_OPEN + "->" + STATUS_APPROVED
                            + " · approved by " + actor + " at " + now + " · " + why,
                    "data_quality_exception", String.valueOf(id), user.getUsername());
            approvedIds.add(id);
        }

        exceptions.saveAll(changed);
        approvals.saveAll(history);
        return new ApprovalResultDto(approvedIds.size(), approvedIds);
    }

    /** Revokes one approval so its exception is open again; reflects in the returned payload. */
    @Transactional
    public DataQualityResponseDto revoke(Long approvalId) {
        if (approvalId == null) throw new IllegalArgumentException("Approval id cannot be null");
        ExceptionApproval approval = approvals.findById(approvalId)
                .orElseThrow(() -> new NotFoundException("Approval not found: " + approvalId));
        revokeApproval(approval);
        return legacyResponse();
    }

    /** Revokes every approval for a lot so all of its acceptable exceptions become visible again. */
    @Transactional
    public RevokeResultDto revokeLot(RevokeLotRequest request) {
        if (request == null || blank(request.lot()))
            throw new IllegalArgumentException("Lot is required to revoke an approval");
        Specification<ExceptionApproval> spec = (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> p = new ArrayList<>();
            addScope(p, root.get("plant"), cb);
            p.add(cb.equal(cb.lower(root.get("batch")), request.lot().trim().toLowerCase()));
            addFilter(p, root.get("source"), cb, request.source());
            addFilter(p, root.get("plant"), cb, request.plant());
            p.add(cb.equal(cb.lower(root.get("status")), "approved"));
            return cb.and(p.toArray(jakarta.persistence.criteria.Predicate[]::new));
        };
        List<ExceptionApproval> rows = approvals.findAll(spec);
        if (rows.isEmpty()) throw new NotFoundException("No approved lot found for " + request.lot());
        List<Long> ids = new ArrayList<>();
        for (ExceptionApproval row : rows) {
            revokeApproval(row);
            ids.add(row.getId());
        }
        log.debug("Revoked {} approval(s) for lot {}", ids.size(), request.lot());
        return new RevokeResultDto(ids.size(), ids);
    }

    private void revokeApproval(ExceptionApproval approval) {
        if (!inScope(approval.getPlant())) throw new AccessDeniedException("Approval is outside your data access");
        if (!"Approved".equalsIgnoreCase(approval.getStatus())) return;

        Long exceptionId = approval.getExceptionId() == null ? approval.getIssueId() : approval.getExceptionId();
        DataQualityException exception = exceptionId == null ? null : exceptions.findById(exceptionId).orElse(null);
        var user = current.require();
        String actor = blank(user.getName()) ? user.getUsername() : user.getName();
        OffsetDateTime now = OffsetDateTime.now();

        if (exception != null) {
            if (!inScope(exception.getPlant())) throw new AccessDeniedException("Exception is outside your data access");
            exception.setPreviousStatus(STATUS_APPROVED);
            exception.setStatus(STATUS_OPEN);
            exception.setApprovedAt(null);
            exception.setApprovedBy(null);
            exception.setApprovalReason(null);
            exception.setUpdatedAt(now);
            exceptions.save(exception);
        }
        approval.setPreviousStatus("Approved");
        approval.setStatus("Revoked");
        approval.setNewStatus(STATUS_OPEN);
        approval.setUpdatedAt(now);
        approvals.save(approval);

        audit.log("Data exception approval revoked",
                "Approval " + approval.getId() + " · lot " + nullToEmpty(approval.getBatch())
                        + " · reopened by " + actor + " at " + now,
                "data_quality_exception", exceptionId == null ? String.valueOf(approval.getId()) : String.valueOf(exceptionId),
                user.getUsername());
    }

    /** Approval history grouped into the lots shown on the Data Entry & Quality screen. */
    @Transactional(readOnly = true)
    public PagedResponse<ApprovedLotDto> approvedLots(String source, String status, int page, int size) {
        Specification<ExceptionApproval> spec = approvalSpec(source, status);
        List<ExceptionApproval> rows = approvals.findAll(spec, Sort.by(Sort.Direction.DESC, "approvedAt")
                .and(Sort.by(Sort.Direction.DESC, "id")));
        Map<String, List<ExceptionApproval>> grouped = new LinkedHashMap<>();
        for (ExceptionApproval a : rows) {
            grouped.computeIfAbsent(lotKey(a), k -> new ArrayList<>()).add(a);
        }
        List<ApprovedLotDto> lots = grouped.values().stream().map(this::toApprovedLot).toList();
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 200);
        int from = Math.min(safePage * safeSize, lots.size());
        int to = Math.min(from + safeSize, lots.size());
        return new PagedResponse<>(lots.subList(from, to), lots.size(), safePage, safeSize,
                (lots.size() + safeSize - 1) / safeSize);
    }

    private ApprovedLotDto toApprovedLot(List<ExceptionApproval> rows) {
        ExceptionApproval first = rows.get(0);
        List<String> names = rows.stream()
                .map(a -> blank(a.getExceptionType()) ? nullToEmpty(a.getException()) : a.getExceptionType())
                .distinct().toList();
        String status = rows.stream().anyMatch(a -> "Approved".equalsIgnoreCase(a.getStatus())) ? "Approved" : "Revoked";
        return new ApprovedLotDto(first.getId(), nullToEmpty(first.getBatch()), displaySource(first.getSource(), first.getSourceFile()),
                names, nullToEmpty(first.getReason()), nullToEmpty(first.getRequester()), status,
                iso(first.getCreatedAt()), iso(first.getApprovedAt()),
                iso(first.getUpdatedAt() == null ? first.getApprovedAt() : first.getUpdatedAt()));
    }

    // ------------------------------------------------------------------ import metadata

    /** Called after a committed manual or automatic import so source data is never hardcoded. */
    @Transactional
    public void recordImport(String source, String importType, String fileName, int recordsImported, String actor) {
        ImportSource row = new ImportSource();
        row.setSource(blank(source) ? "File import" : source);
        row.setImportType(blank(importType) ? "File import" : importType);
        row.setFileName(blank(fileName) ? "Unknown file" : fileName);
        row.setRecordsImported(recordsImported);
        row.setStatus("OK");
        row.setImportedBy(actor);
        row.setImportedAt(OffsetDateTime.now());
        row = importSources.save(row);
        int generated = syncExceptions(row.getSource(), row.getFileName(), row.getId());
        row.setExceptionsGenerated(generated);
        importSources.save(row);
        log.info("Recorded Data Entry & Quality import source {} · {} · {} row(s) · {} exception(s)",
                row.getSource(), row.getFileName(), recordsImported, generated);
    }

    // ------------------------------------------------------------------ helpers

    private List<InventoryItem> scopedInventory() {
        Set<String> visible = current.visiblePlants();
        return inventoryRepo.findAll().stream()
                .filter(i -> visible == null || visible.contains(i.getPlant()))
                .toList();
    }

    private List<DataQualityException> visibleExceptions() {
        Set<String> visible = current.visiblePlants();
        return exceptions.findAll().stream()
                .filter(e -> visible == null || visible.contains(e.getPlant()))
                .toList();
    }

    /** Databases loaded before exception tracking existed must be derived from the inventory they already hold. */
    private void ensureExceptionsBackfilled() {
        if (exceptions.count() == 0L) {
            syncExceptions();
        }
    }

    private boolean inScope(String plant) {
        Set<String> visible = current.visiblePlants();
        return visible == null || visible.contains(plant);
    }

    private ExceptionRecordDto toRecord(DataQualityException e) {
        return new ExceptionRecordDto(e.getId(), e.getInventoryId(), e.getInventoryId(), e.getCode(), e.getBatch(),
                e.getPlant(), e.getExceptionMessage(), e.getExceptionMessage(), e.getExceptionType(),
                displaySource(e.getSource(), e.getSourceFile()), e.getStatus(), iso(e.getCreatedAt()),
                iso(e.getApprovedAt()), e.getApprovedBy(), e.getApprovalReason(),
                STATUS_APPROVED.equals(e.getStatus()));
    }

    private ExceptionApprovalHistoryDto toHistory(ExceptionApproval a) {
        return new ExceptionApprovalHistoryDto(a.getId(), a.getExceptionId() == null ? a.getIssueId() : a.getExceptionId(),
                a.getSource(), a.getException(), a.getReason(), a.getRequester(), a.getApprover(),
                a.getStatus(), iso(a.getCreatedAt()), iso(a.getApprovedAt()));
    }

    private ExceptionApprovalDto legacyApproval(ExceptionApproval a) {
        Long exceptionId = a.getExceptionId() == null ? a.getIssueId() : a.getExceptionId();
        return new ExceptionApprovalDto(a.getId(), exceptionId, a.getCode(), a.getBatch(),
                displaySource(a.getSource(), a.getSourceFile()), a.getException(), a.getReason(),
                a.getRequester(), a.getStatus(), iso(a.getApprovedAt()),
                a.getApprover(), iso(a.getCreatedAt()));
    }

    private ImportSource latestImportSource() {
        return importSources.findTopByOrderByImportedAtDescIdDesc().orElse(null);
    }

    private ImportHistory latestImportHistory() {
        return importHistory.findTopByOrderByImportStartedAtDesc().orElse(null);
    }

    private OffsetDateTime lastSyncTime(ImportSource latest, ImportHistory history) {
        if (history != null && history.getImportCompletedAt() != null) return history.getImportCompletedAt();
        if (history != null && history.getImportStartedAt() != null) return history.getImportStartedAt();
        if (latest != null && latest.getImportedAt() != null) return latest.getImportedAt();
        List<SyncLog> logs = syncLogs.findTop30ByOrderByAtDesc();
        if (logs != null && !logs.isEmpty() && logs.get(0).getAt() != null) return logs.get(0).getAt();
        return parseTime(settings.get("sync.lastRefresh", null));
    }

    private static OffsetDateTime parseTime(String value) {
        if (blank(value)) return null;
        try { return OffsetDateTime.parse(value); } catch (RuntimeException ignored) { return null; }
    }

    private String lotKey(DataQualityException e) { return lotKey(e.getPlant(), e.getCode(), e.getBatch()); }

    private String lotKey(ExceptionApproval a) { return lotKey(a.getPlant(), a.getCode(), a.getBatch()); }

    private String lotKey(InventoryItem i) { return lotKey(i.getPlant(), i.getCode(), i.getBatch()); }

    private static String lotKey(String plant, String code, String batch) {
        return nullToEmpty(plant) + "|" + nullToEmpty(code) + "|" + nullToEmpty(batch);
    }

    private String latestSourceLabel() {
        ImportSource latest = latestImportSource();
        return latest == null ? settings.get("sync.source", "SAP Stock") : latest.getSource();
    }

    private String latestSourceFile() {
        ImportSource latest = latestImportSource();
        return latest == null ? legacyFileName(settings.get("sync.source", "")) : latest.getFileName();
    }

    private Long latestImportId() {
        ImportSource latest = latestImportSource();
        return latest == null ? null : latest.getId();
    }

    /** Source label plus imported file name, e.g. File import (Material Inventory 16112026 (2).XLSX). */
    private static String displaySource(String source, String fileName) {
        if (blank(source)) return "No import yet";
        if (blank(fileName) || source.contains(fileName)) return source;
        return source + " (" + fileName + ")";
    }

    private static String legacyFileName(String source) {
        if (source == null || !source.endsWith(")")) return null;
        int i = source.lastIndexOf(" (");
        return i < 0 ? null : source.substring(i + 2, source.length() - 1);
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static String nullToEmpty(String s) { return s == null ? "" : s; }
    private static String iso(OffsetDateTime t) { return t == null ? null : t.format(ISO_DATE_TIME); }
    private static String iso(LocalDate d) { return d == null ? null : d.toString(); }
}
