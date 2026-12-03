-- =====================================================================
-- V27: Track the current SAP Integration physical file independently
--      from historical import rows. Import history remains append-only
--      audit data; this state answers "is the file in the folder the
--      exact physical file that was already processed?".
--      Forward-only; never edit applied migrations.
-- =====================================================================

ALTER TABLE automatic_import_configuration
    ADD COLUMN IF NOT EXISTS current_file_present BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS current_file_path VARCHAR(760),
    ADD COLUMN IF NOT EXISTS current_file_sha256 VARCHAR(64),
    ADD COLUMN IF NOT EXISTS current_file_size BIGINT,
    ADD COLUMN IF NOT EXISTS current_file_modified_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS current_file_created_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS current_file_processed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS current_file_history_id BIGINT;

-- Backfill the lifecycle state from the legacy "last imported" columns.
-- The first engine run still verifies the live file metadata; this only
-- prevents an unnecessary re-import immediately after the upgrade.
UPDATE automatic_import_configuration
   SET current_file_present = TRUE,
       current_file_path = configured_file_path,
       current_file_sha256 = last_imported_file_sha256,
       current_file_size = last_imported_file_size,
       current_file_modified_at = last_imported_file_modified_at,
       current_file_processed_at = last_successful_import_at
 WHERE current_file_sha256 IS NULL
   AND last_imported_file_sha256 IS NOT NULL;

ALTER TABLE import_history
    ADD COLUMN IF NOT EXISTS file_event VARCHAR(20);

UPDATE import_history
   SET file_event = CASE
       WHEN file_replaced THEN 'REPLACED'
       WHEN status = 'SUCCESS' THEN 'NEW_FILE'
       WHEN status = 'SKIPPED' AND error_message ILIKE 'NO NEW FILE%' THEN 'NONE'
       WHEN status = 'SKIPPED' THEN 'NO_CHANGE'
       ELSE NULL
   END
 WHERE file_event IS NULL;

CREATE INDEX IF NOT EXISTS ix_import_history_file_event
    ON import_history(file_event);
