-- =====================================================================
-- V15: Action Closed & Pipeline Enhancements
--      Columns, flexible stage constraint, and indexes for Action Register,
--      Closed Actions, Pipeline counts, and Function summaries.
-- =====================================================================

ALTER TABLE action_item DROP CONSTRAINT IF EXISTS action_item_stage_check;
ALTER TABLE action_item DROP CONSTRAINT IF EXISTS ck_action_closed;
ALTER TABLE action_item ALTER COLUMN stage TYPE VARCHAR(30);

ALTER TABLE action_item ADD COLUMN IF NOT EXISTS person_id BIGINT REFERENCES responsible_person(id) ON DELETE SET NULL;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS action_plan VARCHAR(1000);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS escalation BOOLEAN DEFAULT FALSE;
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS escalation_level VARCHAR(40);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS updated_by VARCHAR(60);
ALTER TABLE action_item ADD COLUMN IF NOT EXISTS closure_remarks VARCHAR(1000);

-- Sync action_plan and closure_remarks with existing plan and closure
UPDATE action_item SET action_plan = plan WHERE action_plan IS NULL AND plan IS NOT NULL;
UPDATE action_item SET closure_remarks = closure WHERE closure_remarks IS NULL AND closure IS NOT NULL;

-- Add updated stage constraint allowing both TitleCase and UPPERCASE
ALTER TABLE action_item ADD CONSTRAINT ck_action_stage CHECK (
    stage IN ('Prioritized','Owned','In Action','Closed','PRIORITIZED','OWNED','IN_ACTION','CLOSED','IN ACTION')
);

ALTER TABLE action_item ADD CONSTRAINT ck_action_closed CHECK (
    stage NOT IN ('Closed', 'CLOSED') OR (closed_date IS NOT NULL OR closed_at IS NOT NULL)
);

-- Indexes for performance
CREATE INDEX IF NOT EXISTS ix_action_bu_code ON action_item(bu_code);
CREATE INDEX IF NOT EXISTS ix_action_stage ON action_item(stage);
CREATE INDEX IF NOT EXISTS ix_action_priority ON action_item(priority);
CREATE INDEX IF NOT EXISTS ix_action_function_name ON action_item(function_name);
CREATE INDEX IF NOT EXISTS ix_action_person_id ON action_item(person_id);
CREATE INDEX IF NOT EXISTS ix_action_target_date ON action_item(target_date);
CREATE INDEX IF NOT EXISTS ix_action_inventory_id ON action_item(inventory_id);
