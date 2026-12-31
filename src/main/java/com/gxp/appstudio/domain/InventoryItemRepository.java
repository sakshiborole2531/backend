package com.gxp.appstudio.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface InventoryItemRepository extends JpaRepository<InventoryItem, Long> {

    @Query(value = "select i.* from inventory_item i where " + InventoryItemRepository.FILTER, countQuery = "select count(*) from inventory_item i where " + InventoryItemRepository.FILTER, nativeQuery = true)
    Page<InventoryItem> search(@Param("kind") String kind, @Param("status") String status, @Param("plant") String plant, @Param("text") String text, @Param("dueBy") String dueBy, Pageable page);

    String FILTER = """
            (:kind = '' or i.kind = :kind) and (:status = '' or i.status = :status) and (:plant = '' or i.plant = :plant)
            and (:text = '' or i.code ilike :text or i.name ilike :text or i.serial_no ilike :text or i.location ilike :text)
            and (:dueBy = '' or (i.status <> 'Retired' and i.next_due <= cast(nullif(:dueBy, '') as date)))
            """;

    Optional<InventoryItem> findByCode(String code);

    List<InventoryItem> findByKindOrderById(String kind);
}
