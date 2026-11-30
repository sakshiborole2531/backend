-- =====================================================================
-- V16: Data Entry & Quality — exception approvals
--      Persists approvals raised for unresolved data-quality exceptions.
-- =====================================================================

CREATE TABLE IF NOT EXISTS exception_approval (
    id              BIGSERIAL PRIMARY KEY,
    issue_id        BIGINT NOT NULL,
    code            VARCHAR(40),
    batch           VARCHAR(40),
    plant           VARCHAR(120),
    exception_text  VARCHAR(500),
    source          VARCHAR(200),
    reason          VARCHAR(500),
    requester       VARCHAR(120),
    status          VARCHAR(30) NOT NULL DEFAULT 'Approved',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    approved_at     TIMESTAMPTZ
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_exception_approval_issue_status
    ON exception_approval(issue_id, status);
CREATE INDEX IF NOT EXISTS ix_exception_approval_approved_at
    ON exception_approval(approved_at DESC);
