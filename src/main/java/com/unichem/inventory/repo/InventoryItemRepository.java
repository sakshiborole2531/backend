package com.unichem.inventory.repo;

import com.unichem.inventory.domain.InventoryItem;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface InventoryItemRepository extends JpaRepository<InventoryItem, Long> {
    Optional<InventoryItem> findByPlantAndCodeAndBatch(String plant, String code, String batch);
    Optional<InventoryItem> findByPlantAndCodeAndStorageLocAndBatch(String plant, String code, String storageLoc, String batch);
    @Modifying @Query("delete from InventoryItem i where i.plant in :plants")
    int deleteByPlantIn(@Param("plants") Collection<String> plants);

    @Query("SELECT COUNT(b) FROM InventoryItem b WHERE b.unrestrictedQty > 0")
    long countUnrestrictedBatches();

    @Query("SELECT COUNT(b) FROM InventoryItem b WHERE b.qualityQty > 0")
    long countQualityBatches();

    @Query("SELECT COUNT(b) FROM InventoryItem b WHERE b.blockedQty > 0")
    long countBlockedBatches();

    @Query("SELECT COUNT(b) FROM InventoryItem b WHERE b.unrestrictedQty > 0 AND b.plant IN :plants")
    long countUnrestrictedBatchesByPlantIn(@Param("plants") Collection<String> plants);

    @Query("SELECT COUNT(b) FROM InventoryItem b WHERE b.qualityQty > 0 AND b.plant IN :plants")
    long countQualityBatchesByPlantIn(@Param("plants") Collection<String> plants);

    @Query("SELECT COUNT(b) FROM InventoryItem b WHERE b.blockedQty > 0 AND b.plant IN :plants")
    long countBlockedBatchesByPlantIn(@Param("plants") Collection<String> plants);

    long countByPlantIn(Collection<String> plants);

    @Query("SELECT COUNT(i) FROM InventoryItem i WHERE i.plant NOT IN :plants")
    long countByPlantNotIn(@Param("plants") Collection<String> plants);

    @Query("""
            SELECT COALESCE(i.buCode, 'Unknown'),
                   COUNT(i),
                   COALESCE(SUM((COALESCE(i.unrestrictedQty, 0) + COALESCE(i.qualityQty, 0) + COALESCE(i.blockedQty, 0)) * COALESCE(i.unitCost, 0)), 0),
                   COALESCE(SUM(COALESCE(i.unrestrictedQty, 0) * COALESCE(i.unitCost, 0)), 0),
                   COALESCE(SUM(COALESCE(i.qualityQty, 0) * COALESCE(i.unitCost, 0)), 0),
                   COALESCE(SUM(COALESCE(i.blockedQty, 0) * COALESCE(i.unitCost, 0)), 0),
                   COALESCE(SUM(CASE WHEN i.matType = 'Consumable' THEN (COALESCE(i.unrestrictedQty, 0) + COALESCE(i.qualityQty, 0) + COALESCE(i.blockedQty, 0)) * COALESCE(i.unitCost, 0) ELSE 0 END), 0)
            FROM InventoryItem i
            WHERE i.plant IN :plants
            GROUP BY i.buCode
            """)
    List<Object[]> aggregateByBusinessUnitForPlants(@Param("plants") Collection<String> plants);

    @Query("""
            SELECT COALESCE(i.matType, 'Raw Material'),
                   COUNT(DISTINCT i.code),
                   COUNT(i),
                   SUM(CASE WHEN i.unrestrictedQty > 0 THEN 1 ELSE 0 END),
                   SUM(CASE WHEN i.qualityQty > 0 THEN 1 ELSE 0 END),
                   SUM(CASE WHEN i.blockedQty > 0 THEN 1 ELSE 0 END),
                   COALESCE(SUM(COALESCE(i.unrestrictedQty, 0)), 0),
                   COALESCE(SUM(COALESCE(i.qualityQty, 0)), 0),
                   COALESCE(SUM(COALESCE(i.blockedQty, 0)), 0),
                   COALESCE(SUM(COALESCE(i.unrestrictedQty, 0) * COALESCE(i.unitCost, 0)), 0),
                   COALESCE(SUM(COALESCE(i.qualityQty, 0) * COALESCE(i.unitCost, 0)), 0),
                   COALESCE(SUM(COALESCE(i.blockedQty, 0) * COALESCE(i.unitCost, 0)), 0)
            FROM InventoryItem i
            WHERE i.plant IN :plants
            GROUP BY i.matType
            """)
    List<Object[]> aggregateStockStatusByCategoryForPlants(@Param("plants") Collection<String> plants);

    @Query("""
            SELECT i FROM InventoryItem i
            WHERE (:q IS NULL OR :q = ''
                   OR LOWER(i.code) LIKE LOWER(CONCAT('%', :q, '%'))
                   OR LOWER(i.name) LIKE LOWER(CONCAT('%', :q, '%'))
                   OR LOWER(COALESCE(i.batch, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                   OR LOWER(COALESCE(i.storageLoc, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                   OR LOWER(COALESCE(i.subCategory, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                   OR LOWER(COALESCE(i.department, '')) LIKE LOWER(CONCAT('%', :q, '%'))
                   OR LOWER(COALESCE(i.plant, '')) LIKE LOWER(CONCAT('%', :q, '%')))
            """)
    List<InventoryItem> findBySearchTerm(@Param("q") String q);
}
