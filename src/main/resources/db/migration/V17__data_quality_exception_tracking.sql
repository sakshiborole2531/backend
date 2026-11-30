-- =====================================================================
-- V17: Data Entry & Quality — persisted exceptions, approvals and imports
--      Adds an auditable status model and dynamic import source metadata.
--      Builds on the V16 exception_approval table without modifying it.
-- =====================================================================

-- ---------- Approval history: extend the V16 table ----------
-- An exception can be reopened and approved again, so keep a full history.
DROP INDEX IF EXISTS ux_exception_approval_issue_status;

ALTER TABLE exception_approval
    ADD COLUMN IF NOT EXISTS exception_id    BIGINT,
    ADD COLUMN IF NOT EXISTS exception_type  VARCHAR(60),
    ADD COLUMN IF NOT EXISTS source_file     VARCHAR(255),
    ADD COLUMN IF NOT EXISTS approver        VARCHAR(120),
    ADD COLUMN IF NOT EXISTS approved_by     VARCHAR(120),
    ADD COLUMN IF NOT EXISTS previous_status VARCHAR(20),
    ADD COLUMN IF NOT EXISTS new_status      VARCHAR(20),
    ADD COLUMN IF NOT EXISTS created_date    DATE;

-- Backfill rows created by the earlier V16 shape.
UPDATE exception_approval SET exception_id = issue_id WHERE exception_id IS NULL;
UPDATE exception_approval SET approver = requester WHERE approver IS NULL AND requester IS NOT NULL;
UPDATE exception_approval SET approved_by = requester WHERE approved_by IS NULL AND requester IS NOT NULL;
UPDATE exception_approval SET previous_status = 'OPEN' WHERE previous_status IS NULL;
UPDATE exception_approval SET new_status = status WHERE new_status IS NULL;
UPDATE exception_approval SET approved_at = created_at WHERE approved_at IS NULL;
UPDATE exception_approval SET created_date = created_at::date WHERE created_date IS NULL;

CREATE INDEX IF NOT EXISTS ix_exception_approval_exception ON exception_approval(exception_id);
CREATE INDEX IF NOT EXISTS ix_exception_approval_source ON exception_approval(source);

-- ---------- Data-quality exceptions ----------
CREATE TABLE IF NOT EXISTS data_quality_exception (
    id                BIGSERIAL     PRIMARY KEY,
    inventory_id      BIGINT        NOT NULL REFERENCES inventory_item(id) ON DELETE CASCADE,
    dedupe_key        VARCHAR(400)  NOT NULL UNIQUE,
    bu_code           VARCHAR(40),
    plant             VARCHAR(80)   NOT NULL,
    code              VARCHAR(40)   NOT NULL,
    batch             VARCHAR(40)   NOT NULL DEFAULT '',
    source            VARCHAR(200),
    source_file       VARCHAR(255),
    import_id         BIGINT,
    exception_type    VARCHAR(60)   NOT NULL,
    exception_message VARCHAR(500)  NOT NULL,
    status            VARCHAR(20)   NOT NULL DEFAULT 'OPEN'
        CHECK (status IN ('OPEN','APPROVED','REJECTED','RESOLVED')),
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    approved_at       TIMESTAMPTZ,
    approved_by       VARCHAR(120),
    approval_reason   VARCHAR(500),
    previous_status   VARCHAR(20),
    version           BIGINT        NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS ix_dqe_status       ON data_quality_exception(status);
CREATE INDEX IF NOT EXISTS ix_dqe_plant        ON data_quality_exception(plant);
CREATE INDEX IF NOT EXISTS ix_dqe_source       ON data_quality_exception(source);
CREATE INDEX IF NOT EXISTS ix_dqe_type         ON data_quality_exception(exception_type);
CREATE INDEX IF NOT EXISTS ix_dqe_inventory    ON data_quality_exception(inventory_id);
CREATE INDEX IF NOT EXISTS ix_dqe_created      ON data_quality_exception(created_at DESC);

-- ---------- Latest import source information ----------
CREATE TABLE IF NOT EXISTS import_source (
    id                   BIGSERIAL    PRIMARY KEY,
    source               VARCHAR(200) NOT NULL,
    import_type          VARCHAR(60)  NOT NULL,
    file_name            VARCHAR(255) NOT NULL,
    imported_at          TIMESTAMPTZ  NOT NULL DEFAULT now(),
    records_imported     INT          NOT NULL DEFAULT 0,
    exceptions_generated INT          NOT NULL DEFAULT 0,
    status               VARCHAR(20)  NOT NULL DEFAULT 'OK',
    imported_by          VARCHAR(120)
);

CREATE INDEX IF NOT EXISTS ix_import_source_at ON import_source(imported_at DESC, id DESC);
