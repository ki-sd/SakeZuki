-- 공개 파생본에는 회원·제보 FK 없이 권리 원천을 남긴다.
ALTER TABLE IMAGE_ASSET ADD COLUMN ugc_root_asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD INDEX idx_ugc_image_root (ugc_root_asset_id);

-- 공개 권리 이력은 회원과 제보를 삭제한 뒤에도 승인 당시 범위를 확인할 수 있다.
ALTER TABLE IMAGE_RIGHTS_EVENT ADD COLUMN ugc_policy_version VARCHAR(32) CHARACTER SET ascii NULL,
    ADD COLUMN ugc_scope_flags INT NULL CHECK (ugc_scope_flags BETWEEN 1 AND 63),
    ADD CHECK ((ugc_policy_version IS NULL)=(ugc_scope_flags IS NULL));

CREATE TABLE UGC_IMAGE_STOP (
    root_or_asset CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sake_no BIGINT NOT NULL CHECK (sake_no >= 0),
    reason_code ENUM('RIGHTS','PRIVACY','REPORT') NOT NULL,
    actor_no BIGINT NULL,
    stopped_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    PRIMARY KEY (root_or_asset, sake_no),
    INDEX (actor_no),
    FOREIGN KEY (actor_no) REFERENCES MEMBER(no)
) ENGINE=InnoDB;

CREATE TABLE SUBMISSION_MATERIAL_LICENSE (
    submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_no INT NOT NULL,
    material ENUM('INFORMATION','IMAGE') NOT NULL,
    source_asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    policy_version VARCHAR(32) CHARACTER SET ascii NOT NULL,
    scope_flags INT NOT NULL CHECK (scope_flags BETWEEN 1 AND 63),
    accepted_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    valid_until DATETIME(6) NULL,
    PRIMARY KEY (submission_id, revision_no, material, policy_version),
    FOREIGN KEY (submission_id, revision_no) REFERENCES SUBMISSION_REVISION(submission_id, revision_no),
    CHECK ((material='IMAGE') = (source_asset_id IS NOT NULL)),
    CHECK (valid_until IS NULL OR valid_until > accepted_at)
) ENGINE=InnoDB;

CREATE TABLE SUBMISSION_IMAGE_EDIT (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    base_revision INT NOT NULL,
    actor_no BIGINT NULL,
    fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    source_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    root_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    input_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    edit_spec JSON NOT NULL,
    reason VARCHAR(500) NOT NULL,
    ready BOOLEAN NOT NULL DEFAULT FALSE,
    generation BIGINT NOT NULL DEFAULT 1,
    lease_until DATETIME(6) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    source_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (COALESCE(source_id,'')) STORED,
    UNIQUE (submission_id, source_key, fingerprint),
    UNIQUE (submission_id, id),
    INDEX (actor_no, created_at),
    FOREIGN KEY (submission_id, base_revision) REFERENCES SUBMISSION_REVISION(submission_id, revision_no),
    FOREIGN KEY (actor_no) REFERENCES MEMBER(no)
) ENGINE=InnoDB;

CREATE TABLE SUBMISSION_IMAGE_EDIT_REQUEST (
    actor_no BIGINT NOT NULL,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    edit_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    PRIMARY KEY (actor_no, request_key),
    INDEX (actor_no, created_at),
    FOREIGN KEY (actor_no) REFERENCES MEMBER(no),
    FOREIGN KEY (submission_id, edit_id) REFERENCES SUBMISSION_IMAGE_EDIT(submission_id, id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE SUBMISSION_IMAGE_SELECTION (
    submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    revision_no INT NOT NULL,
    asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (submission_id, revision_no),
    UNIQUE (submission_id, revision_no, asset_id),
    FOREIGN KEY (submission_id, revision_no) REFERENCES SUBMISSION_REVISION(submission_id, revision_no),
    FOREIGN KEY (submission_id, asset_id) REFERENCES SUBMISSION_IMAGE_EDIT(submission_id, id),
    FOREIGN KEY (asset_id) REFERENCES IMAGE_ASSET(id)
) ENGINE=InnoDB;

ALTER TABLE SUBMISSION_IMAGE_APPROVAL_JOB
    MODIFY attachment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN material_policy_version VARCHAR(32) CHARACTER SET ascii NULL,
    ADD COLUMN selected_asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT fk_image_job_selection FOREIGN KEY (submission_id, revision_no, selected_asset_id)
        REFERENCES SUBMISSION_IMAGE_SELECTION(submission_id, revision_no, asset_id),
    ADD CHECK (selected_asset_id IS NULL OR material_policy_version IS NOT NULL),
    ADD CHECK ((attachment_id IS NOT NULL AND selected_asset_id IS NULL AND attachment_id=asset_id)
        OR (attachment_id IS NULL AND selected_asset_id IS NOT NULL AND selected_asset_id=asset_id));

CREATE OR REPLACE VIEW IMAGE_CURRENT_PUBLIC_GRANT AS
SELECT r.id, r.asset_id
FROM IMAGE_RIGHTS_EVENT r JOIN IMAGE_ASSET a ON a.id=r.asset_id
WHERE r.id = (SELECT MAX(history.id) FROM IMAGE_RIGHTS_EVENT history WHERE history.asset_id = r.asset_id)
  AND r.decision = 'GRANTED' AND r.scope = 'PUBLIC_WEB'
  AND r.valid_from <= UTC_TIMESTAMP(6) AND (r.valid_until IS NULL OR r.valid_until > UTC_TIMESTAMP(6))
  AND NOT EXISTS (SELECT 1 FROM UGC_IMAGE_STOP s
      WHERE s.root_or_asset=COALESCE(a.ugc_root_asset_id,a.id) AND s.sake_no=0)
  AND NOT EXISTS (SELECT 1 FROM IMAGE_RIGHTS_EVENT parent
      WHERE parent.asset_id=a.ugc_root_asset_id AND parent.asset_id<>a.id
        AND parent.id=(SELECT MAX(h.id) FROM IMAGE_RIGHTS_EVENT h WHERE h.asset_id=parent.asset_id)
        AND (parent.decision IN ('DENIED','REVOKED') OR parent.valid_until<=UTC_TIMESTAMP(6)));

CREATE OR REPLACE VIEW PUBLIC_SAKE_IMAGE AS
SELECT si.id AS link_id, si.active_primary_sake, si.sake_no, si.asset_id,
       d.object_id, d.attempt, d.object_key, d.mime, d.byte_length, d.sha256, d.width, d.height,
       CONCAT('/api/images/sakes/', si.sake_no, '/', si.asset_id) AS image_url
FROM SAKE_IMAGE si
JOIN IMAGE_DELIVERY_CANDIDATE d ON si.asset_id = d.asset_id AND si.object_id = d.object_id
  AND si.rights_event_id = d.rights_event_id
WHERE si.active_primary_sake IS NOT NULL AND NOT EXISTS (SELECT 1 FROM UGC_IMAGE_STOP s
    WHERE s.root_or_asset=si.asset_id AND s.sake_no=si.sake_no);

CREATE OR REPLACE VIEW UGC_VERIFIED_STAGING AS
SELECT a.id AS asset_id, o.id AS object_id, o.attempt, o.object_key, a.transformed_mime AS mime,
       a.transformed_bytes AS bytes, a.transformed_width AS width, a.transformed_height AS height,
       a.transformed_sha256 AS sha256
FROM IMAGE_ASSET a JOIN IMAGE_OBJECT o ON o.asset_id=a.id
WHERE (a.source_type='USER_SUBMISSION' OR (a.source_type='ADMIN' AND a.transform_version='image-v3'
       AND a.ugc_root_asset_id IS NOT NULL)) AND NOT a.erasure_sealed
  AND o.storage_area='STAGING' AND o.storage_state='VERIFIED'
  AND o.stored_bytes=a.transformed_bytes AND o.stored_sha256=a.transformed_sha256
  AND o.object_version=a.transform_version
  AND o.object_key=CONCAT('asset/',a.id,'/',a.transform_version,'/',a.transformed_sha256,
      IF(a.transformed_mime='image/png','.png','.jpg'))
  AND NOT EXISTS (SELECT 1 FROM IMAGE_RIGHTS_EVENT r WHERE r.asset_id=a.id
        AND r.id=(SELECT MAX(h.id) FROM IMAGE_RIGHTS_EVENT h WHERE h.asset_id=a.id)
        AND r.decision IN ('DENIED','REVOKED'))
  AND NOT EXISTS (SELECT 1 FROM UGC_IMAGE_STOP s
        WHERE s.root_or_asset=COALESCE(a.ugc_root_asset_id,a.id) AND s.sake_no=0);
