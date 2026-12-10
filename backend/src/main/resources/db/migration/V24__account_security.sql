CREATE TABLE ACCOUNT_SECURITY_INTENT (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    member_no BIGINT NOT NULL,
    family_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(6) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_epoch BIGINT NOT NULL,
    proof_until_epoch BIGINT,
    proof_provider VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin,
    proof_connection BIGINT,
    proof_password_stamp BINARY(32),
    target_connection BIGINT,
    target_subject VARCHAR(100) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin,
    oauth_provider VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin,
    state_hash BINARY(32) UNIQUE,
    nonce VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
    verifier VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin,
    dispatched_epoch BIGINT,
    FOREIGN KEY (member_no) REFERENCES MEMBER(no),
    INDEX account_intent_expiry (expires_epoch),
    INDEX account_intent_owner (member_no,family_id,expires_epoch),
    CHECK (operation IN ('LINK','UNLINK')),
    CHECK (provider IN ('GOOGLE','NAVER'))
) ENGINE=InnoDB;

CREATE TABLE ACCOUNT_SECURITY_AUDIT (
    no BIGINT AUTO_INCREMENT PRIMARY KEY,
    member_no BIGINT NOT NULL,
    operation VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin,
    outcome VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_epoch BIGINT NOT NULL,
    FOREIGN KEY (member_no) REFERENCES MEMBER(no),
    INDEX account_audit_owner (member_no,event_epoch)
) ENGINE=InnoDB;

CREATE TABLE ACCOUNT_SECURITY_RATE (
    member_no BIGINT NOT NULL,
    operation VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    window_epoch BIGINT NOT NULL,
    hits INT NOT NULL,
    PRIMARY KEY (member_no,operation),
    FOREIGN KEY (member_no) REFERENCES MEMBER(no)
) ENGINE=InnoDB;
