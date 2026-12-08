-- Email notifications configuration + outbox. Configuration values are backend-owned JSON.
ALTER TABLE app_setting ALTER COLUMN value TYPE TEXT;

CREATE TABLE IF NOT EXISTS email_outbox (
    id          BIGSERIAL    PRIMARY KEY,
    at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    event       VARCHAR(120),
    to_address  TEXT,
    cc          TEXT,
    subject     VARCHAR(300) NOT NULL,
    body        TEXT,
    status      VARCHAR(40)  NOT NULL DEFAULT 'PENDING',
    by_user     VARCHAR(120),
    mailto      TEXT
);
CREATE INDEX IF NOT EXISTS ix_email_outbox_at ON email_outbox(at DESC);
CREATE INDEX IF NOT EXISTS ix_email_outbox_status ON email_outbox(status);

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('emailNotifications', '{}', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('notificationContacts', '[]', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('emailEventOptions', '[
  {"key":"approvalWaiting","label":"Approval waiting"},
  {"key":"approvalRejected","label":"Approval rejected"},
  {"key":"statusChanged","label":"Status changed"},
  {"key":"becameBackorder","label":"Became a backorder"},
  {"key":"justificationMissing","label":"Justification missing"},
  {"key":"monthlyPlanSaved","label":"Monthly plan saved"},
  {"key":"actionAssigned","label":"Action assigned"},
  {"key":"actionOverdue","label":"Action overdue"},
  {"key":"actionClosed","label":"Action closed"}
]', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('emailRecipientGroupOptions', '[
  {"key":"approversOfLevel","label":"Approvers of the level"},
  {"key":"plannersOfBusinessDivision","label":"Planners of the business division"},
  {"key":"businessDivisionHead","label":"Business Division Head"},
  {"key":"plantUnitHead","label":"Plant / Unit Head"},
  {"key":"notificationContacts","label":"Notification Contacts"}
]', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('weeklyRecipientOptions', '[
  {"key":"administratorsAndSupplyChainManagers","label":"Administrators and supply chain managers"},
  {"key":"businessDivisionHeads","label":"Business Division heads"},
  {"key":"planners","label":"Planners"},
  {"key":"ownersOfOpenActions","label":"Owners of open actions"},
  {"key":"notificationContactsSummary","label":"Notification contacts (summary)"}
]', now(), 'system')
ON CONFLICT (key) DO NOTHING;

INSERT INTO app_setting (key, value, updated_at, updated_by)
VALUES ('weeklyContentOptions', '[
  {"key":"otifSummary","label":"OTIF summary"},
  {"key":"businessUnits","label":"Business units"},
  {"key":"backorders","label":"Backorders"},
  {"key":"actionPipeline","label":"Action pipeline"},
  {"key":"openActionsByOwner","label":"Open actions by owner"},
  {"key":"actionsClosedThisWeek","label":"Actions closed this week"}
]', now(), 'system')
ON CONFLICT (key) DO NOTHING;
