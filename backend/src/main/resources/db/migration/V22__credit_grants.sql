CREATE TABLE CREDIT_GRANT (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    member_no BIGINT NOT NULL,
    source VARCHAR(24) NOT NULL,
    policy_version VARCHAR(32) NOT NULL,
    reference_id VARCHAR(50) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    issued_amount BIGINT NOT NULL,
    remaining BIGINT NOT NULL,
    issued_at_epoch BIGINT NOT NULL,
    expires_at_epoch BIGINT,
    daily_limited BOOLEAN NOT NULL,
    UNIQUE (member_no,id),
    UNIQUE (member_no,source,reference_id),
    INDEX credit_grant_selection (member_no,source,expires_at_epoch,id),
    INDEX credit_grant_expiry (expires_at_epoch,id,remaining,member_no),
    FOREIGN KEY (member_no) REFERENCES CREDIT_ACCOUNT(member_no) ON DELETE CASCADE,
    CHECK (issued_amount >= 0 AND remaining BETWEEN 0 AND issued_amount),
    CHECK ((source = 'LEGACY' AND expires_at_epoch IS NULL AND NOT daily_limited)
        OR (source = 'ONBOARDING_FREE' AND expires_at_epoch IS NOT NULL
            AND expires_at_epoch > issued_at_epoch AND daily_limited))
) ENGINE=InnoDB;

CREATE TABLE CREDIT_DAILY_USAGE (
    member_no BIGINT NOT NULL,
    service_date DATE NOT NULL,
    daily_limit INT NOT NULL,
    used INT NOT NULL,
    PRIMARY KEY (member_no,service_date),
    FOREIGN KEY (member_no) REFERENCES CREDIT_ACCOUNT(member_no) ON DELETE CASCADE,
    CHECK (daily_limit > 0 AND used BETWEEN 0 AND daily_limit)
) ENGINE=InnoDB;

CREATE TABLE CREDIT_RECONCILIATION (
    member_no BIGINT PRIMARY KEY,
    baseline_balance BIGINT NOT NULL,
    baseline_ledger_id BIGINT NOT NULL,
    FOREIGN KEY (member_no) REFERENCES CREDIT_ACCOUNT(member_no) ON DELETE CASCADE
) ENGINE=InnoDB;

ALTER TABLE RECOMMEND_REQUEST
    ADD COLUMN credit_grant_id BIGINT,
    ADD COLUMN credit_service_date DATE,
    ADD COLUMN debit_category VARCHAR(24),
    ADD COLUMN debit_cost INT,
    ADD FOREIGN KEY (member_no,credit_grant_id) REFERENCES CREDIT_GRANT(member_no,id),
    ADD CHECK ((debit_category IS NULL AND debit_cost IS NULL)
        OR (debit_category IS NOT NULL AND debit_category IN ('LEGACY','ONBOARDING_FREE') AND debit_cost IS NOT NULL AND debit_cost > 0)),
    ADD CHECK (credit_service_date IS NULL OR credit_grant_id IS NOT NULL);

ALTER TABLE CREDIT_LEDGER
    ADD COLUMN credit_grant_id BIGINT,
    ADD COLUMN credit_service_date DATE,
    ADD FOREIGN KEY (member_no,credit_grant_id) REFERENCES CREDIT_GRANT(member_no,id);

INSERT INTO CREDIT_RECONCILIATION(member_no,baseline_balance,baseline_ledger_id)
SELECT a.member_no,a.balance,COALESCE((SELECT MAX(l.id) FROM CREDIT_LEDGER l WHERE l.member_no=a.member_no),0)
FROM CREDIT_ACCOUNT a;

-- RESERVED amounts are already absent from the available balance. Include them
-- only in the bucket's historical maximum so that a subsequent refund fits.
INSERT INTO CREDIT_GRANT(member_no,source,policy_version,reference_id,issued_amount,remaining,issued_at_epoch,daily_limited)
SELECT a.member_no,'LEGACY','v21-migration','V22',a.balance +
    (SELECT COUNT(*) FROM RECOMMEND_REQUEST r JOIN CREDIT_LEDGER l
        ON l.member_no=r.member_no AND l.reference_id=r.id AND l.kind='RESERVE' AND l.delta=-1
        WHERE r.member_no=a.member_no AND r.status='RESERVED'),
    a.balance,UNIX_TIMESTAMP(),FALSE
FROM CREDIT_ACCOUNT a;

UPDATE RECOMMEND_REQUEST r JOIN CREDIT_GRANT g
    ON g.member_no=r.member_no AND g.source='LEGACY' AND g.reference_id='V22'
JOIN CREDIT_LEDGER l ON l.member_no=r.member_no AND l.reference_id=r.id AND l.kind='RESERVE' AND l.delta=-1
SET r.credit_grant_id=g.id
WHERE r.status='RESERVED';

ALTER TABLE MEMBER_ONBOARDING
    ADD COLUMN onboarding_completed_epoch BIGINT,
    ADD COLUMN completion_attempt_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    ADD COLUMN completion_progress_version BIGINT,
    ADD CHECK ((onboarding_completed_epoch IS NULL) = (completion_attempt_id IS NULL)
        AND (onboarding_completed_epoch IS NULL) = (completion_progress_version IS NULL));
