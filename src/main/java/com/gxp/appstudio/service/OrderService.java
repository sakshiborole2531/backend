package com.gxp.appstudio.service;

import com.gxp.appstudio.common.ApiException;
import com.gxp.appstudio.domain.AppRecord;
import com.gxp.appstudio.domain.Application;
import com.gxp.appstudio.engine.Expression;
import com.gxp.appstudio.engine.FormDefinition;
import com.gxp.appstudio.engine.Lookups;
import com.gxp.appstudio.engine.Schedule;
import com.gxp.appstudio.engine.Values;
import com.gxp.appstudio.security.Actor;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Production orders: a typed view of the records of the Production Schedule application. There is one source of truth;
 * creating, changing and submitting an order goes through the same rules and workflow as the record.
 */
@Service
public class OrderService {

    private static final String CODE = "PSC";
    private static final int LIMIT = 2000;

    public record Order(String id, String status, String scheduleStatus, String plant, String product, String unit, String salesOrder, String processOrder, String batchNumber, String productionLine,
            String shift, LocalDate plannedStart, LocalDate plannedEnd, Double plannedQuantity, LocalDate actualStart, LocalDate actualEnd, Double actualQuantity, Integer capacityPercent,
            List<String> conflicts, String createdBy, Integer version) {
    }

    /** One production line with its orders in the period. Percent is the highest load of a day; drafts are listed but not counted. */
    public record Line(String name, Double capacityPerDay, String unit, int peakPercent, List<Order> orders) {
    }

    private final RecordService records;
    private final ApplicationService applications;
    private final AccessPolicy policy;
    private final MasterDataService masters;

    public OrderService(RecordService records, ApplicationService applications, AccessPolicy policy, MasterDataService masters) {
        this.records = records;
        this.applications = applications;
        this.policy = policy;
        this.masters = masters;
    }

    private Application application(Actor actor) {
        return policy.open(actor, applications.byCode(CODE).id);
    }

    public String applicationId(Actor actor) {
        return application(actor).id;
    }

    @Transactional(readOnly = true)
    public List<Order> list(Actor actor, String status, String text) {
        Application application = application(actor);
        return orders(records.all(actor, application, "", status, text, LIMIT), records.all(actor, application, "", "", "", LIMIT), applications.form(application, ""));
    }

    @Transactional(readOnly = true)
    public Order get(Actor actor, String id) {
        AppRecord record = order(actor, id);
        Application application = applications.get(record.applicationId);
        return orders(List.of(record), records.all(actor, application, "", "", "", LIMIT), applications.form(application, "")).getFirst();
    }

    private AppRecord order(Actor actor, String id) {
        AppRecord record = records.find(actor, id);
        if (!record.applicationId.equals(applications.byCode(CODE).id) || !record.formId.isEmpty()) {
            throw ApiException.notFound("The order " + id);
        }
        return record;
    }

    private List<Order> orders(List<AppRecord> wanted, List<AppRecord> all, FormDefinition form) {
        Lookups lookups = masters.lookups();
        List<Schedule.Slot> booked = all.stream().filter(record -> !List.of("Draft", "Rejected", "Withdrawn").contains(record.status))
                .map(record -> Schedule.slot(form, record.id, record.data)).filter(Objects::nonNull).toList();
        return wanted.stream().map(record -> order(record, form, booked, lookups)).toList();
    }

    private static Order order(AppRecord record, FormDefinition form, List<Schedule.Slot> booked, Lookups lookups) {
        Map<String, Object> data = record.data;
        Schedule.Slot own = Schedule.slot(form, record.id, data);
        boolean live = !List.of("Rejected", "Withdrawn").contains(record.status);
        List<String> conflicts = own == null || !live ? List.of() : booked.stream().filter(slot -> !slot.recordId().equals(record.id) && slot.overlaps(own)).map(Schedule.Slot::recordId).toList();
        Double capacity = own == null ? null : Values.number(Expression.evaluate("MASTER(\"line\",{line},\"cap\")", Map.of("line", own.resource()), lookups));
        Integer percent = capacity == null || capacity == 0 ? null : (int) Math.round(own.quantity() / own.days() / capacity * 100);
        return new Order(record.id, record.status, text(data, "schedule_status"), text(data, "plant"), text(data, "product"), text(data, "unit"), text(data, "sales_order"),
                text(data, "process_order"), text(data, "batch_number"), text(data, "production_line"), text(data, "shift"), date(data, "planned_start"), date(data, "planned_end"),
                Values.number(data.get("planned_quantity")), date(data, "actual_start"), date(data, "actual_end"), Values.number(data.get("actual_quantity")), percent, conflicts,
                record.createdBy, record.version);
    }

    private static String text(Map<String, Object> data, String key) {
        return Values.text(data.get(key));
    }

    private static LocalDate date(Map<String, Object> data, String key) {
        String value = text(data, key);
        return value.isEmpty() ? null : LocalDate.parse(value);
    }

    @Transactional
    public Order create(Actor actor, Map<String, Object> data) {
        return get(actor, records.create(actor, application(actor).id, "", data).id);
    }

    @Transactional
    public Order update(Actor actor, String id, Integer version, Map<String, Object> data, String reason) {
        order(actor, id);
        records.save(actor, id, version, data, reason);
        return get(actor, id);
    }

    @Transactional
    public Order submit(Actor actor, String id, Integer version) {
        order(actor, id);
        records.submit(actor, id, version);
        return get(actor, id);
    }

    @Transactional
    public Order withdraw(Actor actor, String id, Integer version, String reason) {
        order(actor, id);
        records.withdraw(actor, id, version, reason);
        return get(actor, id);
    }

    /** Load of every line between two days. */
    @Transactional(readOnly = true)
    public List<Line> lines(Actor actor, LocalDate from, LocalDate to) {
        if (to.isBefore(from) || to.isAfter(from.plusDays(92))) {
            throw ApiException.invalid("Choose a period of up to three months.");
        }
        List<Order> all = list(actor, "", "").stream().filter(order -> !List.of("Rejected", "Withdrawn").contains(order.status()) && order.plannedStart() != null
                && !order.plannedStart().isAfter(to) && !end(order).isBefore(from)).toList();
        Map<String, List<Order>> byLine = new LinkedHashMap<>();
        all.forEach(order -> byLine.computeIfAbsent(order.productionLine(), line -> new ArrayList<>()).add(order));
        List<Line> lines = new ArrayList<>();
        for (Map<String, Object> row : masters.lookups().master("line")) {
            List<Order> orders = byLine.getOrDefault(Values.text(row.get("name")), List.of());
            int peak = 0;
            for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
                LocalDate now = day;
                peak = Math.max(peak, orders.stream().filter(order -> !"Draft".equals(order.status()) && !order.plannedStart().isAfter(now) && !end(order).isBefore(now) && order.capacityPercent() != null).mapToInt(Order::capacityPercent).sum());
            }
            lines.add(new Line(Values.text(row.get("name")), Values.number(row.get("cap")), Values.text(row.get("unit")), peak, orders));
        }
        return lines;
    }

    private static LocalDate end(Order order) {
        return order.plannedEnd() == null || order.plannedEnd().isBefore(order.plannedStart()) ? order.plannedStart() : order.plannedEnd();
    }
}
