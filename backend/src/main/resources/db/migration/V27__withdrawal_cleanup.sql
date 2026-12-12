ALTER TABLE MEMBER
    ADD COLUMN lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN initial_benefit_limited BOOLEAN NOT NULL DEFAULT FALSE;
-- V27 이전 백업에도 같은 회원 키를 재현한다. 신규 가입은 임의 키를 받는다.
UPDATE MEMBER SET lifecycle_id=SHA2(CONCAT('member-v27:',no,':',COALESCE(created_at,'')),256),updated_at=updated_at;
ALTER TABLE MEMBER
    MODIFY lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT (HEX(RANDOM_BYTES(32))),
    ADD UNIQUE KEY member_lifecycle_id (lifecycle_id);

ALTER TABLE MEMBER_WITHDRAWAL DROP FOREIGN KEY MEMBER_WITHDRAWAL_ibfk_1,
    MODIFY receipt_hash BINARY(32) NULL,
    ADD COLUMN lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN policy_version VARCHAR(32) NULL,
    ADD COLUMN stage VARCHAR(16) NOT NULL DEFAULT 'SCRUB',
    ADD COLUMN lease_owner CHAR(36) NULL,
    ADD COLUMN lease_until BIGINT NULL,
    ADD COLUMN generation BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN attempts INT NOT NULL DEFAULT 0,
    ADD COLUMN due_epoch BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN failure_code VARCHAR(32) NULL,
    ADD COLUMN completed_epoch BIGINT NULL,
    ADD COLUMN evidence_until BIGINT NULL,
    ADD COLUMN benefit_until BIGINT NULL,
    ADD COLUMN restore_until BIGINT NULL,
    ADD INDEX withdrawal_due (due_epoch,member_no);

UPDATE MEMBER_WITHDRAWAL w JOIN MEMBER m ON m.no=w.member_no SET w.lifecycle_id=m.lifecycle_id;
ALTER TABLE MEMBER_WITHDRAWAL MODIFY lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    ADD UNIQUE KEY withdrawal_lifecycle_id (lifecycle_id);

CREATE TABLE MEMBER_BENEFIT_GUARD (id TINYINT PRIMARY KEY CHECK (id=1));
INSERT INTO MEMBER_BENEFIT_GUARD VALUES (1);

CREATE TABLE MEMBER_BENEFIT_KEY (
    key_version VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    verifier BINARY(32) NOT NULL
);

CREATE TABLE SOCIAL_INITIAL_BENEFIT (
    provider VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    key_version VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    digest BINARY(32) NOT NULL,
    member_lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_epoch BIGINT NULL,
    policy_version VARCHAR(32) NOT NULL,
    PRIMARY KEY (provider,key_version,digest,member_lifecycle_id),
    INDEX benefit_member (member_lifecycle_id),
    INDEX benefit_expiry (expires_epoch)
);

CREATE TABLE MEMBER_WITHDRAWAL_EVIDENCE (
    lifecycle_id CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    category VARCHAR(20) NOT NULL,
    evidence_id VARCHAR(80) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    facts JSON NOT NULL,
    expires_epoch BIGINT NOT NULL,
    PRIMARY KEY(lifecycle_id,category,evidence_id),
    INDEX withdrawal_evidence_expiry(expires_epoch)
);

CREATE TABLE MEMBER_OBJECT_ERASURE (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    member_no BIGINT NOT NULL,
    asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    storage_area VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_key VARCHAR(300) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    erased BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY erased_object (storage_area,object_key),
    INDEX erasure_member(member_no,erased,id),
    FOREIGN KEY (member_no) REFERENCES MEMBER_WITHDRAWAL(member_no)
);

ALTER TABLE IMAGE_ASSET ADD COLUMN erasure_sealed BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE SUBMISSION_APPROVAL MODIFY actor_no BIGINT NULL;
ALTER TABLE SUBMISSION_EVENT MODIFY actor_no BIGINT NULL;
ALTER TABLE SUBMISSION_REVISION MODIFY author_no BIGINT NULL;
ALTER TABLE CATALOG_IMAGE_RUN MODIFY owner_no BIGINT NULL;
