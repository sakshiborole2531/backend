package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.AssetAccess;
import com.gxp.appstudio.domain.AssetAccessRepository;
import com.gxp.appstudio.domain.InventoryItem;
import com.gxp.appstudio.domain.InventoryItemRepository;
import com.gxp.appstudio.domain.MasterItem;
import com.gxp.appstudio.domain.MasterItemRepository;
import com.gxp.appstudio.engine.Lookups;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Plants, departments, products, lines and the other lists that forms use. */
@Service
public class MasterDataService {

    /** GxP assets are inventory items. They are offered to forms as the master "asset". */
    private static final String ASSET = "asset";
    private static final String ACTIVE = "Active";
    /** The masters of the original application. GxP assets are kept in the inventory. */
    private static final List<String> TYPES = List.of("company", "bu", "plant", "department", "section", "location", "designation", "employee", "product", "line", "cost", "country", "state",
            "currency", "tz", "lang", "doctype", "status", "priority", "reason", "level", "series", "retention");

    public record Change(String code, String name, String parentCode, String status, Map<String, Object> attributes, Integer version, String reason) {
    }

    private final MasterItemRepository items;
    private final InventoryItemRepository inventory;
    private final AssetAccessRepository access;
    private final AuditService audit;
    private final Clock clock;

    public MasterDataService(MasterItemRepository items, InventoryItemRepository inventory, AssetAccessRepository access, AuditService audit, Clock clock) {
        this.items = items;
        this.inventory = inventory;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    /** Reference data for one request. Each list is read once. */
    public Lookups lookups() {
        Map<String, List<Map<String, Object>>> read = new HashMap<>();
        return new Lookups() {
            @Override
            public List<Map<String, Object>> master(String type) {
                return read.computeIfAbsent(type, MasterDataService.this::rows);
            }

            @Override
            public List<String> heldRoles(String employeeId, String assetCode) {
                return access.findByEmployeeIdAndAssetCodeAndStatus(employeeId, assetCode, ACTIVE).stream().map(item -> item.roleName).toList();
            }

            @Override
            public LocalDate today() {
                return LocalDate.now(clock);
            }
        };
    }

    private List<Map<String, Object>> rows(String type) {
        Stream<Map<String, Object>> rows = ASSET.equals(type) ? inventory.findByKindOrderById("ASSET").stream().map(MasterDataService::row)
                : items.findByTypeOrderById(type).stream().map(MasterDataService::row);
        return rows.toList();
    }

    private static Map<String, Object> row(MasterItem item) {
        Map<String, Object> row = new LinkedHashMap<>(item.attributes);
        row.put("code", item.code);
        row.put("name", item.name);
        row.put("parent", item.parentCode);
        row.put("st", item.status);
        return row;
    }

    private static Map<String, Object> row(InventoryItem item) {
        Map<String, Object> row = new LinkedHashMap<>(item.attributes);
        row.put("code", item.code);
        row.put("name", item.name);
        row.put("type", item.category);
        row.put("plant", item.plant);
        row.put("st", "Retired".equals(item.status) ? "Inactive" : ACTIVE);
        return row;
    }

    /** The employee behind a user, or an empty map. */
    public Map<String, Object> employee(String employeeId) {
        return items.findByTypeAndCode("employee", employeeId).map(MasterDataService::row).orElse(Map.of());
    }

    @Transactional(readOnly = true)
    public Map<String, Long> types() {
        Map<String, Long> types = new LinkedHashMap<>();
        TYPES.forEach(type -> types.put(type, 0L));
        items.countByType().forEach(row -> types.put((String) row[0], ((Number) row[1]).longValue()));
        return types;
    }

    @Transactional(readOnly = true)
    public List<MasterItem> list(String type) {
        return items.findByTypeOrderById(type);
    }

    @Transactional
    public MasterItem create(Actor actor, String type, Change change) {
        actor.require("master.edit");
        if (!TYPES.contains(type)) {
            throw ApiException.notFound("The master " + type);
        }
        if (items.findByTypeAndCode(type, change.code().strip()).isPresent()) {
            throw ApiException.conflict("The code " + change.code() + " exists in this master.");
        }
        MasterItem item = new MasterItem();
        item.type = type;
        item.code = change.code().strip();
        apply(item, change);
        if ("employee".equals(type) || "location".equals(type)) {
            item.attributes.put("id", item.code);
        }
        audit.log(actor.id(), Event.of("Master data added", "", type + " " + item.code).change("", item.name).why(change.reason()));
        return items.save(item);
    }

    @Transactional
    public MasterItem update(Actor actor, Long id, Change change) {
        actor.require("master.edit");
        MasterItem item = items.findById(id).orElseThrow(() -> ApiException.notFound("The master entry"));
        ApiException.checkVersion(change.version(), item.version);
        String before = text(item);
        apply(item, change);
        if (!Objects.equals(before, text(item))) {
            audit.log(actor.id(), Event.of("Master data changed", "", item.type + " " + item.code).change(before, text(item)).why(change.reason()));
        }
        return items.save(item);
    }

    private static void apply(MasterItem item, Change change) {
        if (!List.of(ACTIVE, "Inactive").contains(change.status())) {
            throw ApiException.invalid("The status can be Active or Inactive.");
        }
        item.name = change.name().strip();
        item.parentCode = change.parentCode() == null ? "" : change.parentCode().strip();
        item.status = change.status();
        Map<String, Object> attributes = new LinkedHashMap<>(item.attributes == null ? Map.of() : item.attributes);
        if (change.attributes() != null) {
            attributes.putAll(change.attributes());
        }
        item.attributes = attributes;
    }

    private static String text(MasterItem item) {
        return item.name + "; parent " + item.parentCode + "; " + item.status + "; " + Values.audit(item.attributes);
    }

    /** Ends access whose last day has passed. */
    @Transactional
    public void expireAccess() {
        LocalDate today = LocalDate.now(clock);
        for (AssetAccess item : access.findByStatus(ACTIVE)) {
            if (item.tillDate != null && item.tillDate.isBefore(today)) {
                item.status = "Expired";
                access.save(item);
                audit.log(AuditService.SYSTEM, Event.of("Access expired", "", item.requestId).field(item.assetCode + " / " + item.roleName).change(ACTIVE, "Expired"));
            }
        }
    }
}
