ALTER TABLE ACCOUNT_SECURITY_INTENT DROP CHECK ACCOUNT_SECURITY_INTENT_chk_1,
    DROP CHECK ACCOUNT_SECURITY_INTENT_chk_2;

ALTER TABLE ACCOUNT_SECURITY_INTENT
    MODIFY operation VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    MODIFY provider VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN withdrawal_receipt_hash BINARY(32) NULL UNIQUE;

ALTER TABLE ACCOUNT_SECURITY_INTENT
    ADD CONSTRAINT asi_lifecycle_operation CHECK (
        (operation IN ('LINK','UNLINK') AND provider IS NOT NULL AND provider IN ('GOOGLE','NAVER'))
        OR (operation='WITHDRAW' AND provider IS NULL));

CREATE TABLE MEMBER_LIFECYCLE_GUARD (
    id TINYINT PRIMARY KEY CHECK (id=1)
) ENGINE=InnoDB;
INSERT INTO MEMBER_LIFECYCLE_GUARD VALUES (1);

CREATE TABLE MEMBER_WITHDRAWAL (
    member_no BIGINT PRIMARY KEY,
    confirmed_epoch BIGINT NOT NULL,
    receipt_hash BINARY(32) NOT NULL UNIQUE,
    receipt_expires_epoch BIGINT NOT NULL,
    cleanup_status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    physical_delete_after_epoch BIGINT NULL,
    FOREIGN KEY (member_no) REFERENCES MEMBER(no),
    INDEX withdrawal_cleanup (cleanup_status,confirmed_epoch,member_no),
    CHECK (cleanup_status IN ('PENDING','RUNNING','FAILED','COMPLETED'))
) ENGINE=InnoDB;

CREATE TABLE MEMBER_ADMIN_AUDIT (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_no BIGINT NOT NULL,
    target_no BIGINT NOT NULL,
    operation VARCHAR(16) NOT NULL,
    reason VARCHAR(32) NOT NULL,
    before_status VARCHAR(10) NOT NULL,
    after_status VARCHAR(10) NOT NULL,
    revoked_count INT NOT NULL,
    occurred_epoch BIGINT NOT NULL,
    FOREIGN KEY (actor_no) REFERENCES MEMBER(no),
    FOREIGN KEY (target_no) REFERENCES MEMBER(no)
) ENGINE=InnoDB;
