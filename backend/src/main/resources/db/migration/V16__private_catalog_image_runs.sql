-- This is an execution approval for one account. It never confers PUBLIC_WEB rights.
CREATE TABLE CATALOG_IMAGE_RUN (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    plan_sha CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scope_sha CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    owner_no BIGINT NOT NULL,
    execution_mode ENUM('DEVELOPMENT','PRODUCTION') NOT NULL,
    use_scope ENUM('PERSONAL') NOT NULL DEFAULT 'PERSONAL',
    max_jobs INT NOT NULL CHECK (max_jobs BETWEEN 1 AND 4037),
    allow_fallback BOOLEAN NOT NULL,
    approved_by VARCHAR(288) NOT NULL DEFAULT (CURRENT_USER()),
    approved_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    state ENUM('ACTIVE','PAUSED','CANCELLED','REVOKED') NOT NULL DEFAULT 'ACTIVE',
    generation BIGINT NOT NULL DEFAULT 0,
    blocked_count INT NOT NULL DEFAULT 0,
    not_before DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    updated_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)) ON UPDATE CURRENT_TIMESTAMP(6),
    UNIQUE (plan_sha,scope_sha),
    FOREIGN KEY (owner_no) REFERENCES MEMBER(no),
    CHECK (REGEXP_LIKE(plan_sha,'^[a-f0-9]{64}$','c')),
    CHECK (REGEXP_LIKE(scope_sha,'^[a-f0-9]{64}$','c'))
) ENGINE=InnoDB;

CREATE TABLE CATALOG_IMAGE_JOB (
    run_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sake_no BIGINT NOT NULL,
    source_id BIGINT NOT NULL CHECK (source_id > 0),
    catalog_sha CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    legacy_url VARCHAR(1000) NOT NULL,
    preferred_url VARCHAR(1000) NOT NULL,
    fallback_url VARCHAR(1000) NOT NULL,
    requested_url VARCHAR(1000) NULL,
    final_url VARCHAR(1000) NULL,
    asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    delivery_id BIGINT NULL,
    state ENUM('PENDING','RUNNING','RETRY','SUCCEEDED','FAILED','EXCLUDED','CANCELLED') NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    lease_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until DATETIME(6) NULL,
    generation BIGINT NOT NULL DEFAULT 0,
    run_generation BIGINT NOT NULL DEFAULT 0,
    retry_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    failure_code VARCHAR(72) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    updated_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)) ON UPDATE CURRENT_TIMESTAMP(6),
    completed_at DATETIME(6) NULL,
    active_sake BIGINT AS (CASE WHEN state IN ('PENDING','RUNNING','RETRY','SUCCEEDED') THEN sake_no END) STORED,
    PRIMARY KEY (run_id,sake_no),
    UNIQUE (active_sake),
    UNIQUE (asset_id),
    INDEX ix_catalog_image_claim (run_id,state,retry_at,sake_no),
    INDEX ix_catalog_image_state (state),
    FOREIGN KEY (run_id) REFERENCES CATALOG_IMAGE_RUN(id),
    FOREIGN KEY (sake_no) REFERENCES SAKE(no),
    FOREIGN KEY (asset_id,delivery_id) REFERENCES IMAGE_OBJECT(asset_id,id),
    CHECK (REGEXP_LIKE(catalog_sha,'^[a-f0-9]{64}$','c')),
    CHECK ((state='RUNNING' AND lease_owner IS NOT NULL AND lease_until IS NOT NULL)
        OR (state<>'RUNNING' AND lease_owner IS NULL AND lease_until IS NULL)),
    CHECK ((state='SUCCEEDED' AND delivery_id IS NOT NULL AND completed_at IS NOT NULL)
        OR (state<>'SUCCEEDED' AND delivery_id IS NULL))
) ENGINE=InnoDB;

-- Worker write grants go through views restricted to assets owned by an execution.
CREATE VIEW CATALOG_MIGRATION_ASSET AS
SELECT a.* FROM IMAGE_ASSET a
WHERE a.source_type='SAKE_GUIDE'
  AND EXISTS (SELECT 1 FROM CATALOG_IMAGE_JOB j WHERE j.asset_id=a.id)
WITH CASCADED CHECK OPTION;

CREATE VIEW CATALOG_MIGRATION_OBJECT AS
SELECT o.* FROM IMAGE_OBJECT o
WHERE EXISTS (SELECT 1 FROM CATALOG_IMAGE_JOB j WHERE j.asset_id=o.asset_id)
WITH CASCADED CHECK OPTION;
