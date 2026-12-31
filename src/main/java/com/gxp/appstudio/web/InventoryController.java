package com.gxp.appstudio.web;

import com.gxp.appstudio.common.PageResult;
import com.gxp.appstudio.domain.InventoryItem;
import com.gxp.appstudio.security.CurrentActor;
import com.gxp.appstudio.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.Set;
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

/** Instruments and GxP assets. */
@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    public record Input(@NotBlank String kind, @NotBlank @Size(max = 40) String code, @NotBlank @Size(max = 200) String name, @Size(max = 80) String category, @Size(max = 160) String plant,
            @Size(max = 200) String location, @Size(max = 80) String serialNo, boolean gxpCritical, @Size(max = 160) String responsible, LocalDate nextDue, Integer version,
            @NotBlank @Size(max = 1000) String reason) {

        InventoryService.Change change() {
            return new InventoryService.Change(kind, code, name, category, plant, location, serialNo, gxpCritical, responsible, nextDue, version, reason);
        }
    }

    public record Move(@NotBlank String status, @NotNull Integer version, @NotBlank @Size(max = 1000) String reason) {
    }

    public record View(InventoryItem item, Set<String> next) {
    }

    private final InventoryService inventory;
    private final CurrentActor current;

    public InventoryController(InventoryService inventory, CurrentActor current) {
        this.inventory = inventory;
        this.current = current;
    }

    private View view(InventoryItem item) {
        return new View(item, inventory.next(item.status));
    }

    @GetMapping
    public PageResult<InventoryItem> search(@RequestParam(name = "kind", defaultValue = "") String kind, @RequestParam(name = "status", defaultValue = "") String status,
            @RequestParam(name = "plant", defaultValue = "") String plant, @RequestParam(name = "q", defaultValue = "") String text, @RequestParam(name = "dueBy", required = false) LocalDate dueBy,
            @RequestParam(name = "page", defaultValue = "0") int page, @RequestParam(name = "size", defaultValue = "25") int size, @RequestParam(name = "sort", defaultValue = "code") String sort,
            @RequestParam(name = "descending", defaultValue = "false") boolean descending) {
        return inventory.search(current.get(), kind, status, plant, text, dueBy, Math.max(0, page), PageResult.size(size), sort, descending);
    }

    @GetMapping("/{id}")
    public View get(@PathVariable("id") Long id) {
        return view(inventory.get(current.get(), id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public View create(@Valid @RequestBody Input input) {
        return view(inventory.create(current.get(), input.change()));
    }

    @PutMapping("/{id}")
    public View update(@PathVariable("id") Long id, @Valid @RequestBody Input input) {
        return view(inventory.update(current.get(), id, input.change()));
    }

    /** Changes the status. Retiring an item takes the place of deleting it. */
    @PostMapping("/{id}/status")
    public View move(@PathVariable("id") Long id, @Valid @RequestBody Move request) {
        return view(inventory.move(current.get(), id, request.status(), request.version(), request.reason()));
    }
}
