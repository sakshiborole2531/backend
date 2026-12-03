-- =====================================================================
-- V21: Automatic Daily Import folder scan, SHA-256 de-duplication,
--      scheduled start time, and the "update existing & add new" mode.
-- =====================================================================

ALTER TABLE automatic_import_configuration
    ADD COLUMN IF NOT EXISTS scheduled_start_time VARCHAR(5) NOT NULL DEFAULT '06:00',
    ADD COLUMN IF NOT EXISTS last_imported_file_sha256 VARCHAR(64);

ALTER TABLE automatic_import_configuration
    ALTER COLUMN configured_file_name SET DEFAULT 'LATEST',
    ALTER COLUMN configured_file_path SET DEFAULT 'C:\Inventory_Sap\LATEST',
    ALTER COLUMN import_mode SET DEFAULT 'UPSERT';

-- Only convert factory-default rows so explicitly chosen folders/files are preserved.
UPDATE automatic_import_configuration
SET configured_file_name = 'LATEST',
    configured_file_path = 'C:\Inventory_Sap\LATEST'
WHERE configured_file_name = 'SAP_Inventory.xlsx'
  AND configured_file_path = 'C:\Inventory_Sap\SAP_Inventory.xlsx';

UPDATE automatic_import_configuration
SET import_mode = 'UPSERT'
WHERE import_mode IN ('REPLACE_IN_SCOPE', 'REPLACE', 'replace', 'upsert', 'add');

ALTER TABLE import_history
    ADD COLUMN IF NOT EXISTS file_sha256 VARCHAR(64),
    ADD COLUMN IF NOT EXISTS records_read INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS records_inserted INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS records_updated INT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS records_skipped INT NOT NULL DEFAULT 0;

-- Backfill the new counters from the legacy columns for existing history rows.
UPDATE import_history
SET records_read = total_records,
    records_inserted = added_records,
    records_updated = updated_records,
    records_skipped = failed_records
WHERE records_read = 0 AND records_inserted = 0 AND records_updated = 0 AND records_skipped = 0;

CREATE INDEX IF NOT EXISTS ix_import_history_file_sha256 ON import_history(file_sha256);
CREATE INDEX IF NOT EXISTS ix_auto_import_last_sha256 ON automatic_import_configuration(last_imported_file_sha256);

-- Replace the inline status check with one that also accepts SKIPPED runs.
DO $$
DECLARE
    constraint_name text;
BEGIN
    FOR constraint_name IN
        SELECT conname
        FROM pg_constraint
        WHERE conrelid = 'import_history'::regclass
          AND contype = 'c'
          AND pg_get_constraintdef(oid) ILIKE '%status%'
    LOOP
        EXECUTE format('ALTER TABLE import_history DROP CONSTRAINT %I', constraint_name);
    END LOOP;
END $$;

ALTER TABLE import_history
    ADD CONSTRAINT import_history_status_check
    CHECK (status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED', 'SKIPPED', 'CANCELLED'));
