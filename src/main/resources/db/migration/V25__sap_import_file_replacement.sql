-- =====================================================================
-- V25: SAP Integration file replacement metadata for sync log/history.
--      Forward-only; never edit applied migrations.
-- =====================================================================

ALTER TABLE import_history
    ADD COLUMN IF NOT EXISTS previous_file_sha256 VARCHAR(64),
    ADD COLUMN IF NOT EXISTS new_file_sha256 VARCHAR(64),
    ADD COLUMN IF NOT EXISTS file_replaced BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE import_history
   SET new_file_sha256 = file_sha256
 WHERE new_file_sha256 IS NULL AND file_sha256 IS NOT NULL;

UPDATE automatic_import_configuration
   SET configured_file_name = 'Material_Inventory.xlsx',
       configured_file_path = CASE
           WHEN configured_folder_path IS NULL OR configured_folder_path = '' THEN 'C:\\Inventory_Sap\\Material_Inventory.xlsx'
           ELSE configured_folder_path || '\\Material_Inventory.xlsx'
       END
 WHERE configured_file_name IN ('LATEST', 'AUTO', '*', 'SAP_Inventory.xlsx');

CREATE INDEX IF NOT EXISTS ix_import_history_previous_sha256
    ON import_history(previous_file_sha256);
