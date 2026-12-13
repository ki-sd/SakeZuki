CREATE TABLE RECOMMEND_CANDIDATE_EVALUATION (
    evaluation_namespace CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    food_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    generation CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    direction VARCHAR(8) NOT NULL DEFAULT 'SAKE',
    language CHAR(2) NOT NULL DEFAULT 'ko',
    food_label VARCHAR(120) NOT NULL,
    model VARCHAR(128) NOT NULL,
    prompt_version VARCHAR(80) NOT NULL,
    retrieval_version VARCHAR(40) NOT NULL,
    payload JSON,
    generated_at BIGINT,
    expires_at BIGINT NOT NULL,
    PRIMARY KEY (evaluation_namespace, food_key),
    INDEX (expires_at),
    CHECK (direction='SAKE' AND language='ko'),
    CHECK ((payload IS NULL AND generated_at IS NULL) OR
           (payload IS NOT NULL AND generated_at IS NOT NULL AND expires_at > generated_at
            AND JSON_TYPE(JSON_EXTRACT(payload, '$.candidates'))='ARRAY'
            AND COALESCE(JSON_LENGTH(payload, '$.candidates'),0) BETWEEN 3 AND 10))
) ENGINE=InnoDB;
