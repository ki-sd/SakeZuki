CREATE TABLE ONBOARDING_VERIFICATION_ATTEMPT (
    attempt_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    sequence_no BIGINT NOT NULL AUTO_INCREMENT UNIQUE,
    member_no BIGINT NOT NULL,
    purpose VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    provider VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    progress_version BIGINT NOT NULL,
    policy_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    state VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issued_epoch BIGINT NOT NULL,
    expires_epoch BIGINT NOT NULL,
    token_hash BINARY(32) UNIQUE,
    provider_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    lease_epoch BIGINT,
    execution_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    submissions INT NOT NULL DEFAULT 0,
    verified_epoch BIGINT,
    verified_until_epoch BIGINT,
    consumed_epoch BIGINT,
    outcome VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin,
    FOREIGN KEY (member_no) REFERENCES MEMBER(no),
    INDEX verify_member_progress (member_no,purpose,progress_version,sequence_no),
    INDEX verify_expiry (expires_epoch),
    CHECK (state IN ('ISSUED','PROCESSING','VERIFIED','REJECTED','CONSUMED','EXPIRED')),
    CHECK (expires_epoch > issued_epoch),
    CHECK (submissions BETWEEN 0 AND 3),
    CHECK (state <> 'PROCESSING' OR
           (token_hash IS NOT NULL AND execution_id IS NOT NULL AND lease_epoch IS NOT NULL AND submissions > 0)),
    CHECK ((state = 'CONSUMED') = (consumed_epoch IS NOT NULL)),
    CHECK (state NOT IN ('VERIFIED','CONSUMED') OR
           (token_hash IS NOT NULL AND verified_epoch IS NOT NULL AND verified_until_epoch IS NOT NULL
            AND verified_until_epoch > verified_epoch))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ONBOARDING_RATE_LIMIT (
    member_no BIGINT NOT NULL,
    operation VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    window_epoch BIGINT NOT NULL,
    hits INT NOT NULL,
    PRIMARY KEY (member_no,operation),
    FOREIGN KEY (member_no) REFERENCES MEMBER(no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
