-- =====================================================================
-- V12: Additional indexes on inventory_item to optimize Inventory by
--      Category filtering, stock status filtering, department filtering,
--      and case-insensitive search on description, code, and batch.
-- =====================================================================

CREATE INDEX IF NOT EXISTS ix_inv_dept        ON inventory_item(department);
CREATE INDEX IF NOT EXISTS ix_inv_storage_loc ON inventory_item(storage_loc);
CREATE INDEX IF NOT EXISTS ix_inv_code_lower  ON inventory_item(LOWER(code));
CREATE INDEX IF NOT EXISTS ix_inv_name_lower  ON inventory_item(LOWER(name));
CREATE INDEX IF NOT EXISTS ix_inv_batch_lower ON inventory_item(LOWER(batch));
