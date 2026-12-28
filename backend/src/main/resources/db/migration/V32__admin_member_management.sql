ALTER TABLE MEMBER
    ADD COLUMN account_class VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNCLASSIFIED',
    ADD COLUMN admin_revision BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT member_account_class CHECK (account_class IN ('GENERAL','OPERATIONS','TEST','UNCLASSIFIED')),
    ADD CONSTRAINT member_admin_revision CHECK (admin_revision >= 0),
    ADD INDEX member_signup_order (created_at,no),
    ADD INDEX member_class_signup (account_class,created_at,no);

ALTER TABLE MEMBER_ADMIN_AUDIT
    ADD COLUMN before_class VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN after_class VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT member_audit_class CHECK (
        (operation='CLASSIFY' AND before_class IS NOT NULL AND after_class IS NOT NULL
            AND before_class IN ('GENERAL','OPERATIONS','TEST','UNCLASSIFIED')
            AND after_class IN ('GENERAL','OPERATIONS','TEST','UNCLASSIFIED') AND before_class<>after_class)
        OR (operation<>'CLASSIFY' AND before_class IS NULL AND after_class IS NULL)),
    ADD INDEX member_audit_target_order (target_no,id);
