-- Generic, action-driven email notification configuration.
-- Rules are backend-owned; the Angular screen only renders these values and options.

CREATE TABLE IF NOT EXISTS email_configuration (
    id               BIGSERIAL    PRIMARY KEY,
    action_key       VARCHAR(160) NOT NULL,
    action_label     VARCHAR(200),
    email_type       VARCHAR(40)  NOT NULL DEFAULT 'NOTIFICATION_ONLY',
    recipients_to    TEXT,
    recipients_cc    TEXT,
    recipients_bcc   TEXT,
    subject          VARCHAR(300) NOT NULL,
    body             TEXT,
    report_name      VARCHAR(160),
    report_format    VARCHAR(20),
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_by       VARCHAR(120)
);
CREATE INDEX IF NOT EXISTS ix_email_configuration_action ON email_configuration(action_key);
CREATE INDEX IF NOT EXISTS ix_email_configuration_active ON email_configuration(active);

-- Delivery history / outbox. Existing rows stay valid; new columns describe generic action emails.
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS action_key          VARCHAR(160);
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS action_label        VARCHAR(200);
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS bcc                 TEXT;
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS notification_type   VARCHAR(40) DEFAULT 'NOTIFICATION_ONLY';
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS attachment_name     VARCHAR(255);
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS attachment_format   VARCHAR(20);
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS error_message       TEXT;
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS retry_count         INTEGER DEFAULT 0;
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS config_id           BIGINT;
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS updated_at          TIMESTAMPTZ DEFAULT now();

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('emailNotificationSettings', '{"enabled":false,"fromEmail":"ims.unichemlabs@unichemlabs.com"}', now(), 'system')
ON CONFLICT (key) DO NOTHING;

-- Trigger/action list is data, not a frontend constant. New triggers can be added here (or by future modules)
-- without any Angular change. placeholders are also supplied by the backend per action.
INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('emailActionOptions', '[
  {"key":"user.created","label":"User Created","module":"Users & Access","placeholders":["userName","userEmail","role","date"]},
  {"key":"user.approved","label":"User Approved","module":"Users & Access","placeholders":["userName","userEmail","approvedBy","date"]},
  {"key":"user.rejected","label":"User Rejected","module":"Users & Access","placeholders":["userName","userEmail","rejectedBy","reason","date"]},
  {"key":"purchase.request.created","label":"Purchase Request Created","module":"Purchase","placeholders":["requestId","userName","requestedBy","date"]},
  {"key":"purchase.request.approved","label":"Purchase Request Approved","module":"Purchase","placeholders":["requestId","userName","approvedBy","status","date"]},
  {"key":"purchase.request.rejected","label":"Purchase Request Rejected","module":"Purchase","placeholders":["requestId","userName","rejectedBy","reason","date"]},
  {"key":"inventory.report.generated","label":"Inventory Report Generated","module":"Inventory","placeholders":["reportName","userName","date"]},
  {"key":"inventory.threshold.alert","label":"Inventory Threshold Alert","module":"Inventory","placeholders":["materialCode","materialName","currentStock","threshold","date"]},
  {"key":"approval.waiting","label":"Approval Waiting","module":"Approvals","placeholders":["requestId","userName","status","date"]},
  {"key":"approval.rejected","label":"Approval Rejected","module":"Approvals","placeholders":["requestId","userName","reason","date"]},
  {"key":"action.assigned","label":"Action Assigned","module":"Actions","placeholders":["actionId","userName","owner","targetDate","date"]},
  {"key":"action.overdue","label":"Action Overdue","module":"Actions","placeholders":["actionId","userName","owner","daysOverdue","date"]},
  {"key":"action.closed","label":"Action Closed","module":"Actions","placeholders":["actionId","userName","closedBy","date"]}
]', now(), 'system')
ON CONFLICT (key) DO NOTHING;

-- Report catalogue is backend-owned. The backend generates the attachment; Angular only stores the selection.
INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('emailReportOptions', '[
  {"key":"inventory","label":"Inventory Report","formats":["PDF","EXCEL"]},
  {"key":"inventory-aging","label":"Inventory Aging Report","formats":["PDF","EXCEL"]},
  {"key":"expiry-monitoring","label":"Expiry Monitoring Report","formats":["PDF","EXCEL"]},
  {"key":"action-register","label":"Action Register","formats":["PDF","EXCEL"]},
  {"key":"user-directory","label":"User Directory","formats":["EXCEL"]}
]', now(), 'system')
ON CONFLICT (key) DO NOTHING;
