CREATE TABLE SAKE_CHANGE_HISTORY (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    sake_no BIGINT NOT NULL,
    actor_no BIGINT NULL,
    origin VARCHAR(24) NOT NULL,
    submission_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    changes JSON NOT NULL,
    occurred_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    KEY idx_sake_change_history (sake_no, id),
    KEY idx_sake_change_actor (actor_no),
    FOREIGN KEY (sake_no) REFERENCES SAKE(no),
    FOREIGN KEY (actor_no) REFERENCES MEMBER(no) ON DELETE SET NULL
) ENGINE=InnoDB;
