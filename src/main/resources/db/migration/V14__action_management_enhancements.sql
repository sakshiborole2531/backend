-- =====================================================================
-- V14: Action Management Enhancements
--      Columns and indexes for dynamic action & exception tracking,
--      assignment, escalation, closure, and performance.
-- =====================================================================

ALTER TABLE action_item ADD COLUMN IF NOT EXISTS inventory_id BIGINT REFERENCES inventory_item(id) ON DELETE SET NULL;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS owner_id VARCHAR(120);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS risk_score INT DEFAULT 0;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS status VARCHAR(30) DEFAULT 'OPEN';
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS escalation_status VARCHAR(60);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS escalated_by VARCHAR(60);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS escalated_at TIMESTAMPTZ;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS escalation_remarks VARCHAR(500);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS assigned_at TIMESTAMPTZ;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS assigned_by VARCHAR(60);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS closed_at TIMESTAMPTZ;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS department VARCHAR(80);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS stock_status VARCHAR(60);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS age_days INT;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS shelf_life_days INT;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS created_at TIMESTAMPTZ DEFAULT now();

-- Synchronize status for existing records
UPDATE action_item
SET status = CASE WHEN stage = 'Closed' THEN 'CLOSED' ELSE 'OPEN' END
WHERE status IS NULL OR status = '';

-- Synchronize assigned_at for existing assigned records
UPDATE action_item
SET assigned_at = created_at
WHERE assigned_at IS NULL AND stage IN ('Owned', 'In Action', 'Closed');

-- Performance indexes
CREATE INDEX IF NOT EXISTS ix_action_status ON action_item(status);
CREATE INDEX IF NOT EXISTS ix_action_priority ON action_item(priority);
CREATE INDEX IF NOT EXISTS ix_action_person ON action_item(person);
CREATE INDEX IF NOT EXISTS ix_action_owner_id ON action_item(owner_id);
CREATE INDEX IF NOT EXISTS ix_action_inv_id ON action_item(inventory_id);
CREATE INDEX IF NOT EXISTS ix_action_escalated ON action_item(escalation_status);
CREATE INDEX IF NOT EXISTS ix_action_dept ON action_item(department);
CREATE INDEX IF NOT EXISTS ix_action_stock_status ON action_item(stock_status);
CREATE INDEX IF NOT EXISTS ix_action_created_at ON action_item(created_at);
