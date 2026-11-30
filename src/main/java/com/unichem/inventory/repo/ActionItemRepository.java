package com.unichem.inventory.repo;

import com.unichem.inventory.domain.ActionItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface ActionItemRepository extends JpaRepository<ActionItem, String>, JpaSpecificationExecutor<ActionItem> {
    @Query(value = "select nextval('action_seq')", nativeQuery = true)
    long nextSeq();

    List<ActionItem> findByItemKeyAndStageNot(String itemKey, String stage);
    List<ActionItem> findByItemKeyAndStatusNot(String itemKey, String status);
    List<ActionItem> findByItemKey(String itemKey);
    List<ActionItem> findByInventoryId(Long inventoryId);
    List<ActionItem> findByInventoryIdAndStageNot(Long inventoryId, String stage);
    List<ActionItem> findByInventoryIdAndStatusNot(Long inventoryId, String status);

    @Query("select distinct a.itemKey from ActionItem a where a.stage <> 'Closed' and upper(a.status) <> 'CLOSED' and a.itemKey is not null")
    java.util.Set<String> findOpenItemKeys();

    @Query("""
            SELECT a.buCode,
                   SUM(CASE WHEN a.stage <> 'Closed' THEN 1 ELSE 0 END),
                   SUM(CASE WHEN a.stage <> 'Closed' AND a.targetDate IS NOT NULL AND a.targetDate < CURRENT_DATE THEN 1 ELSE 0 END),
                   SUM(CASE WHEN a.stage = 'Closed' THEN 1 ELSE 0 END)
            FROM ActionItem a
            WHERE a.plant IS NULL OR a.plant IN :visiblePlants
            GROUP BY a.buCode
            """)
    List<Object[]> aggregateActionCountsByBuForVisiblePlants(@Param("visiblePlants") Collection<String> visiblePlants);
}
