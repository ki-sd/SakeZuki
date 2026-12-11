ALTER TABLE AUTH_TOKEN_FAMILY
    ADD COLUMN login_method VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'LEGACY_UNKNOWN',
    ADD COLUMN login_connection_no BIGINT NULL,
    ADD COLUMN created_at_epoch BIGINT NULL,
    ADD COLUMN last_refresh_at_epoch BIGINT NULL,
    ADD COLUMN browser VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNKNOWN',
    ADD COLUMN operating_system VARCHAR(12) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNKNOWN',
    ADD COLUMN revoked_at_epoch BIGINT NULL,
    ADD COLUMN revoke_reason VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD INDEX atf_member_active (member_no, revoked, expires_at_epoch),
    ADD CONSTRAINT atf_login_method CHECK (login_method IN ('PASSWORD','GOOGLE','NAVER','DEMO','LEGACY_UNKNOWN')),
    ADD CONSTRAINT atf_login_connection CHECK ((login_method IN ('GOOGLE','NAVER')) = (login_connection_no IS NOT NULL));

-- Keep the internal reference after a family expires without keeping tokens or requiring an FK to it.
ALTER TABLE ACCOUNT_SECURITY_AUDIT
    ADD COLUMN session_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL;
