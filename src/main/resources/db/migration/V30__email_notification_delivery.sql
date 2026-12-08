-- V30: Email delivery attachments and sent timestamp for the backend email outbox/history.

ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS attachment_path VARCHAR(1024);
ALTER TABLE email_outbox ADD COLUMN IF NOT EXISTS sent_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS ix_email_outbox_attachment_path ON email_outbox(attachment_path);
