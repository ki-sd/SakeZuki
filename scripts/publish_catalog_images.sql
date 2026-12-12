-- Parameters are validated and provided by publish_catalog_images.sh.
-- Batch mode stops on any SQL error. The isolated session rolls back on disconnect.
CREATE TEMPORARY TABLE img04_assertion (
    requirement VARCHAR(80) PRIMARY KEY,
    satisfied BOOLEAN NOT NULL,
    CHECK (satisfied = TRUE)
) ENGINE=InnoDB;
CREATE TEMPORARY TABLE img04_target (
    sake_no BIGINT PRIMARY KEY,
    asset_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    object_id BIGINT NOT NULL,
    already_published BOOLEAN NOT NULL
) ENGINE=InnoDB;

SET TRANSACTION ISOLATION LEVEL READ COMMITTED;
START TRANSACTION;
INSERT INTO img04_assertion VALUES ('approved target and parameters', COALESCE(
    DATABASE()=@schema AND @expected_success BETWEEN 1 AND 4037 AND @expected_404 BETWEEN 0 AND 4036
    AND @apply IN (0,1) AND CHAR_LENGTH(@evidence) BETWEEN 1 AND 500
    AND (@valid_until IS NULL OR @valid_until>UTC_TIMESTAMP(6)), FALSE));

-- Follow the catalog writer's lock order, then exclude activity on this specific run.
SELECT id AS catalog_mutex FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1 FOR UPDATE;
SELECT id AS locked_run FROM CATALOG_IMAGE_RUN WHERE id=@run FOR UPDATE;
INSERT INTO img04_assertion SELECT 'approved production run and owner', EXISTS (
    SELECT 1 FROM CATALOG_IMAGE_RUN r JOIN MEMBER m ON m.no=r.owner_no AND m.status='ACTIVE'
    WHERE r.id=@run AND r.owner_no=@owner AND r.execution_mode='PRODUCTION' AND r.state='ACTIVE'
      AND r.max_jobs=@expected_success+@expected_404
) AND EXISTS (SELECT 1 FROM GUIDE_CATALOG_WRITE_MUTEX WHERE id=1);

SELECT state, failure_code, COUNT(*) AS jobs FROM CATALOG_IMAGE_JOB WHERE run_id=@run
GROUP BY state, failure_code ORDER BY state, failure_code;
SELECT sake_no, source_id, failure_code FROM CATALOG_IMAGE_JOB
WHERE run_id=@run AND state='FAILED' AND failure_code='SOURCE_HTTP_404' ORDER BY sake_no;
INSERT INTO img04_assertion SELECT 'terminal job counts', COUNT(*)=@expected_success+@expected_404
    AND COALESCE(SUM(state='SUCCEEDED'),0)=@expected_success
    AND COALESCE(SUM(state='FAILED' AND failure_code='SOURCE_HTTP_404'),0)=@expected_404
FROM CATALOG_IMAGE_JOB WHERE run_id=@run;

-- Serialize with the existing rights writer, which locks IMAGE_ASSET before appending.
SELECT COUNT(*) INTO @locked_assets FROM (
    SELECT a.id
    FROM CATALOG_IMAGE_JOB j JOIN IMAGE_ASSET a ON a.id=j.asset_id
    WHERE j.run_id=@run AND j.state='SUCCEEDED'
    FOR UPDATE OF a
) AS locked_assets;
INSERT INTO img04_assertion VALUES ('asset locks', @locked_assets=@expected_success);

SET @actor=CONCAT('IMG-04:',@run,':owner:',@owner);
INSERT INTO img04_target (sake_no,asset_id,object_id,already_published)
SELECT j.sake_no, j.asset_id, o.id, si.id IS NOT NULL
FROM CATALOG_IMAGE_JOB j
JOIN SAKE s ON s.no=j.sake_no AND s.source_id=j.source_id
JOIN IMAGE_ASSET a ON a.id=j.asset_id AND a.source_type='SAKE_GUIDE'
JOIN IMAGE_OBJECT o ON o.asset_id=a.id AND o.id=j.delivery_id
LEFT JOIN SAKE_IMAGE si ON si.active_primary_sake=j.sake_no
WHERE j.run_id=@run AND j.state='SUCCEEDED'
  AND NOT a.erasure_sealed
  AND o.storage_area='DELIVERY' AND o.storage_state='VERIFIED'
  AND o.stored_sha256=a.transformed_sha256 AND o.stored_bytes=a.transformed_bytes
  AND o.object_version=a.transform_version
  AND o.object_key=CONCAT('asset/',a.id,'/',a.transform_version,'/',a.transformed_sha256,
                          IF(a.transformed_mime='image/png','.png','.jpg'))
  AND ((si.id IS NULL AND NOT EXISTS (SELECT 1 FROM IMAGE_RIGHTS_EVENT h WHERE h.asset_id=a.id))
       OR (si.asset_id=a.id AND si.object_id=o.id AND EXISTS (
           SELECT 1 FROM IMAGE_CURRENT_PUBLIC_GRANT g JOIN IMAGE_RIGHTS_EVENT e ON e.id=g.id
           WHERE g.asset_id=a.id AND g.id=si.rights_event_id
             AND BINARY e.evidence_ref=BINARY @evidence AND BINARY e.decided_by=BINARY @actor
             AND e.valid_until <=> @valid_until)));

SELECT COUNT(*) AS eligible, COALESCE(SUM(already_published),0) AS already_published,
       @expected_success-COUNT(*) AS conflicting_or_unverified
FROM img04_target;
INSERT INTO img04_assertion SELECT 'verified non-conflicting links', COUNT(*)=@expected_success FROM img04_target;

INSERT INTO IMAGE_RIGHTS_EVENT (asset_id,decision,scope,evidence_ref,decided_by,valid_from,valid_until)
SELECT asset_id,'GRANTED','PUBLIC_WEB',@evidence,@actor,UTC_TIMESTAMP(6),@valid_until
FROM img04_target WHERE @apply=1 AND NOT already_published ORDER BY sake_no;

INSERT INTO SAKE_IMAGE (sake_no,asset_id,object_id,rights_event_id,is_primary)
SELECT t.sake_no,t.asset_id,t.object_id,d.rights_event_id,TRUE
FROM img04_target t JOIN IMAGE_DELIVERY_CANDIDATE d ON d.asset_id=t.asset_id AND d.object_id=t.object_id
WHERE @apply=1 AND NOT t.already_published ORDER BY t.sake_no;

INSERT INTO img04_assertion SELECT 'public links verified', @apply=0 OR COUNT(*)=@expected_success
FROM img04_target t JOIN PUBLIC_SAKE_IMAGE p
    ON p.active_primary_sake=t.sake_no AND p.asset_id=t.asset_id AND p.object_id=t.object_id;
COMMIT;

SELECT @apply AS applied, COUNT(*) AS verified_images,
       COALESCE(SUM(already_published),0) AS reused_public_links,
       @apply * COALESCE(SUM(NOT already_published),0) AS new_public_links
FROM img04_target;
