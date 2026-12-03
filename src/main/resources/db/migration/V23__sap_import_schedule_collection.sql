-- Flexible daily SAP inventory import schedule (any number of HH:mm slots per organization).
CREATE TABLE IF NOT EXISTS sap_import_schedule (
    id              BIGSERIAL    PRIMARY KEY,
    organization_id BIGINT       NOT NULL DEFAULT 1,
    time            VARCHAR(5)   NOT NULL,
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT sap_import_schedule_time_chk CHECK (time ~ '^([01]\d|2[0-3]):[0-5]\d$')
);

CREATE INDEX IF NOT EXISTS ix_sap_import_schedule_org ON sap_import_schedule(organization_id);
CREATE UNIQUE INDEX IF NOT EXISTS ux_sap_import_schedule_active_time
    ON sap_import_schedule(organization_id, time) WHERE enabled;

-- Initial daily slots for a fresh installation. These are editable/deletable rows, not fixed fields.
INSERT INTO sap_import_schedule (organization_id, time, enabled) VALUES (1, '02:00', TRUE);
INSERT INTO sap_import_schedule (organization_id, time, enabled) VALUES (1, '13:00', TRUE);
INSERT INTO sap_import_schedule (organization_id, time, enabled) VALUES (1, '18:00', TRUE);
