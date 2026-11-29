-- =====================================================================
-- V13: Additional indexes to support fast Business Unit-wise comparison
--      and drill-down queries on inventory_item and action_item.
-- =====================================================================

CREATE INDEX IF NOT EXISTS ix_inv_lying_since  ON inventory_item(lying_since);
CREATE INDEX IF NOT EXISTS ix_action_bu_stage  ON action_item(bu_code, stage, target_date);
