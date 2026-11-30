-- =====================================================================
-- V18: Data Entry & Quality — lot-level approval fields
--      Extends the V16/V17 approval table without changing existing data.
-- =====================================================================

ALTER TABLE exception_approval
    ADD COLUMN IF NOT EXISTS updated_at TIMESTAMPTZ;

UPDATE exception_approval
SET updated_at = COALESCE(approved_at, created_at)
WHERE updated_at IS NULL;

CREATE INDEX IF NOT EXISTS ix_exception_approval_lot
    ON exception_approval(batch, plant, source);
