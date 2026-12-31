package com.gxp.appstudio.service;

import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.AssetAccess;
import com.gxp.appstudio.domain.AssetAccessRepository;
import com.gxp.appstudio.domain.InventoryItem;
import com.gxp.appstudio.domain.InventoryItemRepository;
import com.gxp.appstudio.engine.Expression;
import com.gxp.appstudio.engine.Options;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.service.AuditService.Event;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Updates the access register when a GxP user access request is approved. It keeps the register only: accounts in other
 * systems, and accounts of this platform, are changed by their administrators.
 */
@Service
public class AccessRequestService {

    private static final String APPLICATION_ROLE = "GxP application role";
    private static final Set<String> ADDING = Set.of("New user account", "Additional role", "Temporary access", "Change role");

    private final AssetAccessRepository access;
    private final InventoryItemRepository inventory;
    private final AuditService audit;
    private final Clock clock;

    public AccessRequestService(AssetAccessRepository access, InventoryItemRepository inventory, AuditService audit, Clock clock) {
        this.access = access;
        this.inventory = inventory;
        this.audit = audit;
        this.clock = clock;
    }

    public void carryOut(AppRecord record) {
        Map<String, Object> data = record.data;
        String employee = Expression.employeeId(data.get("requested_for"));
        if (employee.isEmpty()) {
            return;
        }
        List<String> categories = Values.strings(data.get("access_category"));
        for (String category : categories) {
            if (!APPLICATION_ROLE.equals(category)) {
                String other = Values.text(data.get("other_specify"));
                grant(record, employee, Options.STANDARD_CONTROLS, "Other".equals(category) && !other.isEmpty() ? "Other: " + other : category);
            }
        }
        InventoryItem asset = inventory.findByKindOrderById("ASSET").stream().filter(item -> item.name.equals(data.get("asset")) || item.code.equals(data.get("asset"))).findFirst().orElse(null);
        if (asset == null || !categories.isEmpty() && !categories.contains(APPLICATION_ROLE)) {
            return;
        }
        String type = Values.text(data.get("request_type"));
        List<String> remove = Values.strings(data.get("roles_to_remove"));
        List<AssetAccess> held = access.findByEmployeeIdAndAssetCodeAndStatus(employee, asset.code, "Active");
        if (ADDING.contains(type)) {
            if ("Change role".equals(type)) {
                held.stream().filter(item -> remove.contains(item.roleName)).forEach(item -> revoke(record, item, "Role changed"));
            }
            Values.strings(data.get("roles_requested")).forEach(role -> grant(record, employee, asset.code, role));
        } else if ("Remove role".equals(type)) {
            held.stream().filter(item -> remove.contains(item.roleName)).forEach(item -> revoke(record, item, "Role removed on request"));
        } else if ("Deactivate account".equals(type)) {
            held.forEach(item -> revoke(record, item, "Account deactivated"));
        } else {
            audit.log(AuditService.SYSTEM, Event.of("Password reset".equals(type) ? "Password reset in asset" : "Account unlocked in asset", record.applicationId, record.id)
                    .field(asset.name).change("", data.get("account_id")));
        }
    }

    private static LocalDate date(Object value) {
        return Values.blank(value) ? null : LocalDate.parse(Values.text(value));
    }

    private void grant(AppRecord record, String employee, String asset, String role) {
        Map<String, Object> data = record.data;
        LocalDate until = "Temporary".equals(data.get("duration")) ? date(data.get("to_date")) : "Temporary access".equals(data.get("request_type")) ? date(data.get("access_end_date")) : null;
        AssetAccess item = access.findByEmployeeIdAndAssetCodeAndStatus(employee, asset, "Active").stream().filter(found -> found.roleName.equals(role)).findFirst().orElse(null);
        if (item == null) {
            item = new AssetAccess();
            item.employeeId = employee;
            item.assetCode = asset;
            item.roleName = role;
            item.accountId = Values.text(data.get("account_id"));
            item.fromDate = date(Values.blank(data.get("from_date")) ? data.get("implementation_date") : data.get("from_date"));
            if (item.fromDate == null) {
                item.fromDate = LocalDate.now(clock);
            }
            item.status = "Active";
            item.createdAt = clock.instant();
        }
        item.requestId = record.id;
        item.tillDate = until;
        access.save(item);
        audit.log(AuditService.SYSTEM, Event.of("Access granted", record.applicationId, record.id).field(employee + " / " + asset + " / " + role)
                .change("", "Active" + (until == null ? "" : " until " + until)).why(Values.text(data.get("reason"))));
    }

    private void revoke(AppRecord record, AssetAccess item, String reason) {
        item.status = "Revoked";
        access.save(item);
        audit.log(AuditService.SYSTEM, Event.of("Access revoked", record.applicationId, record.id).field(item.employeeId + " / " + item.assetCode + " / " + item.roleName)
                .change("Active", "Revoked").why(reason));
    }
}
