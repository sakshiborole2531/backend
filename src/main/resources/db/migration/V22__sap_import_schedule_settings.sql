-- Default SAP inventory import schedule slots.
-- Values are loaded by the SAP Integration UI from /api/masters/settings and can be changed there.
INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('sap.schedule.morning', '02:00', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('sap.schedule.afternoon', '13:00', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('sap.schedule.evening', '18:00', now(), 'system')
ON CONFLICT (key) DO NOTHING;
