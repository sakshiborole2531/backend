-- =====================================================================
-- V24: Convert the SAP import schedule collection to a proper dynamic
--      scheduler: one configuration owns any number of TIME schedule rows.
--      Forward-only correction for V22/V23; never edit applied migrations.
-- =====================================================================

ALTER TABLE automatic_import_configuration
    ADD COLUMN IF NOT EXISTS timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata';

-- V22 seeded fixed slot names from the old UI concept. The dynamic scheduler
-- now owns all schedule rows, so remove those obsolete setting keys.
DELETE FROM app_setting
 WHERE key IN ('sap.schedule.morning', 'sap.schedule.afternoon', 'sap.schedule.evening');

-- Replace the partial (enabled-only) index with a full unique constraint on
-- the parent configuration + schedule time.
DROP INDEX IF EXISTS ux_sap_import_schedule_active_time;

ALTER TABLE sap_import_schedule
    ADD COLUMN IF NOT EXISTS scheduler_config_id BIGINT,
    ADD COLUMN IF NOT EXISTS schedule_time TIME;

UPDATE sap_import_schedule s
   SET scheduler_config_id = c.id
  FROM automatic_import_configuration c
 WHERE c.organization_id = s.organization_id
   AND s.scheduler_config_id IS NULL;

UPDATE sap_import_schedule
   SET scheduler_config_id = (SELECT id FROM automatic_import_configuration ORDER BY id LIMIT 1)
 WHERE scheduler_config_id IS NULL;

UPDATE sap_import_schedule
   SET schedule_time = time::time without time zone
 WHERE schedule_time IS NULL
   AND time IS NOT NULL;

-- If a database somehow contains duplicates, keep the oldest row per slot.
DELETE FROM sap_import_schedule s
 USING sap_import_schedule d
 WHERE s.scheduler_config_id = d.scheduler_config_id
   AND s.schedule_time = d.schedule_time
   AND s.id > d.id;

ALTER TABLE sap_import_schedule
    ALTER COLUMN scheduler_config_id SET NOT NULL,
    ALTER COLUMN schedule_time SET NOT NULL;

ALTER TABLE sap_import_schedule DROP COLUMN IF EXISTS organization_id;
ALTER TABLE sap_import_schedule DROP COLUMN IF EXISTS time;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'fk_sap_import_schedule_config'
    ) THEN
        ALTER TABLE sap_import_schedule
            ADD CONSTRAINT fk_sap_import_schedule_config
            FOREIGN KEY (scheduler_config_id)
            REFERENCES automatic_import_configuration(id)
            ON DELETE CASCADE;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conname = 'uq_sap_import_schedule_config_time'
    ) THEN
        ALTER TABLE sap_import_schedule
            ADD CONSTRAINT uq_sap_import_schedule_config_time
            UNIQUE (scheduler_config_id, schedule_time);
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS ix_sap_import_schedule_config
    ON sap_import_schedule(scheduler_config_id, schedule_time);
