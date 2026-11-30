package com.unichem.inventory.repo;

import com.unichem.inventory.domain.InventoryItem;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.time.LocalDate;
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

    /** Lightweight cache fingerprint: row count and newest update timestamp. */
    @Query("select count(i), max(i.updatedAt) from InventoryItem i")
    Object[] inventoryFingerprint();

    /**
     * Single PostgreSQL aggregation for the two Visibility consumable cards.
     * Category is resolved with the same number-series master rules used by CalcService:
     * a matching BU/pattern overrides the stored mat_type, otherwise mat_type is the fallback.
     * Aging follows the >agingDays rule (non-moving and long-lying take precedence) for Consumable Aging >180 days.
     * Lying follows the existing LL365 rule: consumable inventory older than longLyingDays.
     */
    @Query(value = """
            WITH scoped AS (
                SELECT i.id,
                       i.code,
                       i.name,
                       i.batch,
                       i.plant,
                       i.bu_code,
                       btrim(i.bu_code) AS target_bu_code,
                       COALESCE((
                           SELECT b.code
                           FROM business_unit b
                           WHERE b.active = TRUE
                             AND (lower(btrim(b.code)) = lower(btrim(i.bu_code))
                               OR lower(btrim(b.name)) = lower(btrim(i.bu_code))
                               OR EXISTS (
                                   SELECT 1
                                   FROM regexp_split_to_table(COALESCE(b.alias, ''), '[,;|]') a
                                   WHERE lower(btrim(a)) = lower(btrim(i.bu_code))))
                           ORDER BY CASE WHEN lower(btrim(b.code)) = lower(btrim(i.bu_code)) THEN 0 ELSE 1 END
                           LIMIT 1), btrim(i.bu_code)) AS target_bu,
                       i.mat_type,
                       i.department,
                       i.storage_loc,
                       i.sub_category,
                       i.receipt_date,
                       COALESCE(i.lying_since, i.receipt_date) AS lying_date,
                       COALESCE(i.last_issue_date, COALESCE(i.lying_since, i.receipt_date)) AS idle_date,
                       (COALESCE(i.unrestricted_qty, 0) + COALESCE(i.quality_qty, 0) + COALESCE(i.blocked_qty, 0)) * COALESCE(i.unit_cost, 0) AS stock_value,
                       COALESCE(i.unrestricted_qty, 0) AS unrestricted_qty,
                       COALESCE(i.quality_qty, 0) AS quality_qty,
                       COALESCE(i.blocked_qty, 0) AS blocked_qty
                FROM inventory_item i
                WHERE ((:unrestrictedScope = TRUE AND i.plant NOT IN (:inactivePlants))
                       OR i.plant IN (:visiblePlants))
                  AND (:bu IS NULL OR lower(btrim(i.bu_code)) = lower(btrim(:bu)))
                  AND (:plant IS NULL OR lower(btrim(i.plant)) = lower(btrim(:plant)))
                  AND (:dept IS NULL OR lower(btrim(i.department)) = lower(btrim(:dept)))
                  AND (:loc IS NULL OR lower(btrim(i.storage_loc)) = lower(btrim(:loc)))
                  AND (:fromDate IS NULL OR i.receipt_date >= CAST(:fromDate AS date))
                  AND (:toDate IS NULL OR i.receipt_date <= CAST(:toDate AS date))
                  AND (:minValue IS NULL
                       OR (COALESCE(i.unrestricted_qty, 0) + COALESCE(i.quality_qty, 0) + COALESCE(i.blocked_qty, 0)) * COALESCE(i.unit_cost, 0) >= CAST(:minValue AS double precision))
                  AND (:status IS NULL
                       OR (lower(btrim(:status)) = 'unrestricted' AND COALESCE(i.unrestricted_qty, 0) > 0)
                       OR (lower(btrim(:status)) = 'quality' AND COALESCE(i.quality_qty, 0) > 0)
                       OR (lower(btrim(:status)) = 'blocked' AND COALESCE(i.blocked_qty, 0) > 0))
            ),
            resolved AS (
                SELECT s.*, COALESCE(ns.category, s.mat_type) AS resolved_category
                FROM scoped s
                LEFT JOIN LATERAL (
                    SELECT NULLIF(btrim(n.category), '') AS category
                    FROM number_series_bu_map n
                    WHERE n.active = TRUE
                      AND lower(btrim(n.business_unit)) IN ('all', lower(btrim(s.target_bu)), lower(btrim(s.target_bu_code)))
                      AND inventory_series_matches(s.code, n.series_pattern)
                    ORDER BY CASE WHEN lower(btrim(n.business_unit)) = 'all' THEN 1 ELSE 0 END,
                             length(btrim(n.series_pattern)) DESC,
                             n.id
                    LIMIT 1
                ) ns ON TRUE
            ),
            flagged AS (
                SELECT r.*,
                       (lower(btrim(r.resolved_category)) = 'consumable'
                        AND r.lying_date < CAST(:asOf AS date) - CAST(:agingDays AS integer)
                        AND NOT (r.idle_date < CAST(:asOf AS date) - CAST(:nonMovingDays AS integer))
                        AND NOT (r.lying_date < CAST(:asOf AS date) - CAST(:longLyingDays AS integer))) AS aging_flag,
                       (lower(btrim(r.resolved_category)) = 'consumable'
                        AND r.lying_date < CAST(:asOf AS date) - CAST(:longLyingDays AS integer)) AS lying_flag
                FROM resolved r
            )
            SELECT COUNT(*) FILTER (WHERE aging_flag),
                   COALESCE(SUM(CASE WHEN aging_flag THEN stock_value ELSE 0 END), 0),
                   COUNT(*) FILTER (WHERE lying_flag),
                   COALESCE(SUM(CASE WHEN lying_flag THEN stock_value ELSE 0 END), 0)
            FROM flagged
            WHERE ((:catGoods = TRUE AND lower(btrim(resolved_category)) <> 'consumable')
                   OR (:catGoods = FALSE AND :cat IS NULL)
                   OR (:catGoods = FALSE AND :cat IS NOT NULL
                       AND lower(btrim(resolved_category)) = lower(btrim(:cat))))
              AND (:q IS NULL
                   OR lower(concat_ws(' ', code, name, batch, storage_loc, sub_category, department, plant, resolved_category))
                      LIKE '%' || lower(btrim(:q)) || '%')
            """, nativeQuery = true)
    Object[] aggregateConsumableKpis(@Param("asOf") LocalDate asOf,
                                     @Param("agingDays") int agingDays,
                                     @Param("longLyingDays") int longLyingDays,
                                     @Param("nonMovingDays") int nonMovingDays,
                                     @Param("bu") String bu,
                                     @Param("plant") String plant,
                                     @Param("cat") String cat,
                                     @Param("catGoods") boolean catGoods,
                                     @Param("status") String status,
                                     @Param("dept") String dept,
                                     @Param("loc") String loc,
                                     @Param("q") String q,
                                     @Param("minValue") Double minValue,
                                     @Param("fromDate") String fromDate,
                                     @Param("toDate") String toDate,
                                     @Param("visiblePlants") Collection<String> visiblePlants,
                                     @Param("inactivePlants") Collection<String> inactivePlants,
                                     @Param("unrestrictedScope") boolean unrestrictedScope);
}
