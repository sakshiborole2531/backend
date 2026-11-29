package com.unichem.inventory.repo;

import com.unichem.inventory.domain.ActionItem;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface ActionItemRepository extends JpaRepository<ActionItem, String> {
    @Query(value = "select nextval('action_seq')", nativeQuery = true)
    long nextSeq();
    List<ActionItem> findByItemKeyAndStageNot(String itemKey, String stage);
    List<ActionItem> findByItemKey(String itemKey);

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
