package com.gxp.appstudio.web;

import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.OrderService;
import com.gxp.appstudio.service.OrderService.Order;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Production orders. They are the records of the Production Schedule application. */
@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    public record Input(@NotBlank @Size(max = 160) String plant, @NotBlank @Size(max = 200) String product, @NotBlank @Size(max = 80) String salesOrder, @Size(max = 80) String processOrder,
            @Size(max = 80) String batchNumber, @NotBlank @Size(max = 200) String productionLine, @NotBlank @Size(max = 40) String shift, @NotNull LocalDate plannedStart, @NotNull LocalDate plannedEnd,
            @NotNull @Positive BigDecimal plannedQuantity, Integer version, @Size(max = 1000) String reason) {

        Map<String, Object> data() {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("plant", plant);
            data.put("product", product);
            data.put("sales_order", salesOrder);
            data.put("process_order", processOrder == null ? "" : processOrder);
            data.put("batch_number", batchNumber == null ? "" : batchNumber);
            data.put("production_line", productionLine);
            data.put("shift", shift);
            data.put("planned_start", plannedStart.toString());
            data.put("planned_end", plannedEnd.toString());
            data.put("planned_quantity", plannedQuantity.stripTrailingZeros().scale() <= 0 ? (Object) plannedQuantity.longValue() : (Object) plannedQuantity.doubleValue());
            return data;
        }
    }

    private final OrderService orders;
    private final CurrentActor current;

    public OrderController(OrderService orders, CurrentActor current) {
        this.orders = orders;
        this.current = current;
    }

    @GetMapping
    public List<Order> list(@RequestParam(name = "status", defaultValue = "") String status, @RequestParam(name = "q", defaultValue = "") String text) {
        return orders.list(current.get(), status, text);
    }

    @GetMapping("/application")
    public Map<String, String> application() {
        return Map.of("id", orders.applicationId(current.get()));
    }

    @GetMapping("/lines")
    public List<OrderService.Line> lines(@RequestParam("from") LocalDate from, @RequestParam("to") LocalDate to) {
        return orders.lines(current.get(), from, to);
    }

    @GetMapping("/{id}")
    public Order get(@PathVariable("id") String id) {
        return orders.get(current.get(), id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Order create(@Valid @RequestBody Input input) {
        return orders.create(current.get(), input.data());
    }

    @PutMapping("/{id}")
    public Order update(@PathVariable("id") String id, @Valid @RequestBody Input input) {
        return orders.update(current.get(), id, input.version(), input.data(), input.reason());
    }

    @PostMapping("/{id}/submit")
    public Order submit(@PathVariable("id") String id, @Valid @RequestBody RecordController.Version request) {
        return orders.submit(current.get(), id, request.version());
    }

    /** Orders are GxP records: they are withdrawn with a reason, never erased. */
    @PostMapping("/{id}/withdraw")
    public Order withdraw(@PathVariable("id") String id, @Valid @RequestBody RecordController.Reason request) {
        return orders.withdraw(current.get(), id, request.version(), request.reason());
    }
}
