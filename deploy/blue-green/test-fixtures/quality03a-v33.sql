CREATE TABLE RECOMMEND_OBSERVATION (
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    expires_at_epoch BIGINT NOT NULL,
    metrics JSON NOT NULL,
    PRIMARY KEY (request_id),
    INDEX ix_recommend_observation_expires (expires_at_epoch),
    CONSTRAINT fk_recommend_observation_request FOREIGN KEY (request_id)
        REFERENCES RECOMMEND_REQUEST(id) ON DELETE CASCADE
) ENGINE=InnoDB;
