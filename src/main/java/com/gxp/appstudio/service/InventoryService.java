package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.common.PageResult;
import com.gxp.appstudio.domain.InventoryItem;
import com.gxp.appstudio.domain.InventoryItemRepository;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Instruments and GxP assets. */
@Service
public class InventoryService {

    private static final String EDIT = "master.edit";
    private static final String IN_USE = "In use";
    private static final String RETIRED = "Retired";
    /** Allowed next states. Retired is final. */
    private static final Map<String, Set<String>> NEXT = Map.of(IN_USE, Set.of("Under calibration", "Do not use", RETIRED), "Under calibration", Set.of(IN_USE, "Do not use"),
            "Do not use", Set.of("Under calibration", IN_USE, RETIRED), RETIRED, Set.of());
    private static final Map<String, String> SORT = Map.of("code", "code", "name", "name", "due", "next_due", "status", "status");

    public record Change(String kind, String code, String name, String category, String plant, String location, String serialNo, boolean gxpCritical, String responsible, LocalDate nextDue,
            Integer version, String reason) {
    }

    private final InventoryItemRepository items;
    private final AuditService audit;
    private final Clock clock;

    public InventoryService(InventoryItemRepository items, AuditService audit, Clock clock) {
        this.items = items;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResult<InventoryItem> search(Actor actor, String kind, String status, String plant, String text, LocalDate dueBy, int page, int size, String sort, boolean descending) {
        actor.requireAny("record.view", EDIT);
        PageRequest request = PageRequest.of(page, size, Sort.by(descending ? Sort.Direction.DESC : Sort.Direction.ASC, SORT.getOrDefault(sort, "code")).and(Sort.by("id")));
        return PageResult.of(items.search(kind, status, plant, PageResult.like(text), dueBy == null ? "" : dueBy.toString(), request), item -> item);
    }

    @Transactional(readOnly = true)
    public InventoryItem get(Actor actor, Long id) {
        actor.requireAny("record.view", EDIT);
        return items.findById(id).orElseThrow(() -> ApiException.notFound("The item"));
    }

    public Set<String> next(String status) {
        return NEXT.getOrDefault(status, Set.of());
    }

    @Transactional
    public InventoryItem create(Actor actor, Change change) {
        actor.require(EDIT);
        if (!Set.of("INSTRUMENT", "ASSET").contains(change.kind())) {
            throw ApiException.invalid("Choose instrument or asset.");
        }
        if (items.findByCode(change.code().strip()).isPresent()) {
            throw ApiException.conflict("The code " + change.code() + " exists.");
        }
        InventoryItem item = new InventoryItem();
        item.kind = change.kind();
        item.code = change.code().strip();
        item.status = IN_USE;
        item.attributes = new LinkedHashMap<>();
        apply(actor, item, change);
        audit.log(actor.id(), Event.of("Inventory item added", "", item.code).change("", text(item)).why(change.reason()));
        return items.save(item);
    }

    @Transactional
    public InventoryItem update(Actor actor, Long id, Change change) {
        actor.require(EDIT);
        InventoryItem item = get(actor, id);
        ApiException.checkVersion(change.version(), item.version);
        if (RETIRED.equals(item.status)) {
            throw ApiException.conflict("A retired item cannot be changed.");
        }
        String before = text(item);
        apply(actor, item, change);
        if (!before.equals(text(item))) {
            audit.log(actor.id(), Event.of("Inventory item changed", "", item.code).change(before, text(item)).why(change.reason()));
        }
        return items.save(item);
    }

    @Transactional
    public InventoryItem move(Actor actor, Long id, String status, Integer version, String reason) {
        actor.require(EDIT);
        InventoryItem item = get(actor, id);
        ApiException.checkVersion(version, item.version);
        if (!next(item.status).contains(status)) {
            throw ApiException.conflict("An item that is " + item.status + " cannot become " + status + ".");
        }
        LocalDate today = LocalDate.now(clock);
        if (IN_USE.equals(status) && "INSTRUMENT".equals(item.kind) && item.nextDue != null && item.nextDue.isBefore(today)) {
            throw ApiException.conflict("The calibration was due on " + item.nextDue + ". Enter the new due date before you put the instrument in use.");
        }
        audit.log(actor.id(), Event.of("Inventory status changed", "", item.code).change(item.status, status).why(reason));
        item.status = status;
        stamp(actor, item);
        return items.save(item);
    }

    private void apply(Actor actor, InventoryItem item, Change change) {
        item.name = change.name().strip();
        item.category = text(change.category());
        item.plant = text(change.plant());
        item.location = text(change.location());
        item.serialNo = text(change.serialNo());
        item.gxpCritical = change.gxpCritical();
        item.responsible = text(change.responsible());
        item.nextDue = change.nextDue();
        stamp(actor, item);
    }

    private void stamp(Actor actor, InventoryItem item) {
        item.updatedBy = actor.id();
        item.updatedAt = clock.instant();
    }

    private static String text(String value) {
        return value == null ? "" : value.strip();
    }

    private static String text(InventoryItem item) {
        return String.join("; ", List.of(item.name, item.category, item.plant, item.location, item.serialNo, item.gxpCritical ? "critical" : "not critical", item.responsible,
                item.nextDue == null ? "no due date" : "due " + item.nextDue));
    }
}
