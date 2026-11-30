-- =====================================================================
-- V19: Inventory identity must include storage location.
--      The previous unique key (plant, code, batch) merges distinct source
--      rows when the same material/plant is held in more than one storage
--      location, and it is especially unsafe for blank batches.
-- =====================================================================

UPDATE inventory_item
SET storage_loc = ''
WHERE storage_loc IS NULL;

ALTER TABLE inventory_item
    ALTER COLUMN storage_loc SET NOT NULL;

ALTER TABLE inventory_item
    DROP CONSTRAINT IF EXISTS uq_inventory_key;

CREATE UNIQUE INDEX uq_inventory_key
    ON inventory_item (plant, code, storage_loc, batch);
