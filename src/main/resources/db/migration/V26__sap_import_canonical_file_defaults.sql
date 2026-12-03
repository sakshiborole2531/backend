-- =====================================================================
-- V26: Normalize SAP Integration canonical file defaults/paths.
--      V25 was already applied with the original path escaping; this
--      forward-only migration corrects existing rows and column defaults.
-- =====================================================================

ALTER TABLE automatic_import_configuration
    ALTER COLUMN configured_file_name SET DEFAULT 'Material_Inventory.xlsx',
    ALTER COLUMN configured_file_path SET DEFAULT 'C:\Inventory_Sap\Material_Inventory.xlsx';

UPDATE automatic_import_configuration
   SET configured_file_path = CASE
           WHEN configured_folder_path IS NULL OR btrim(configured_folder_path) = ''
               THEN 'C:\Inventory_Sap\Material_Inventory.xlsx'
           ELSE rtrim(configured_folder_path, '\') || '\Material_Inventory.xlsx'
       END
 WHERE configured_file_name = 'Material_Inventory.xlsx';
