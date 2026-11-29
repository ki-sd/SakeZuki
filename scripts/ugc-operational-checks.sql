-- Run against the approved catalog using an authorized read-only connection.
START TRANSACTION READ ONLY;

SELECT version, success, installed_on FROM flyway_schema_history ORDER BY installed_rank;

SELECT state, COUNT(*) AS jobs,
       SUM(CASE WHEN due_at <= UTC_TIMESTAMP(6) THEN 1 ELSE 0 END) AS due_jobs,
       MAX(GREATEST(0,TIMESTAMPDIFF(SECOND,due_at,UTC_TIMESTAMP(6)))) AS oldest_due_seconds
FROM SUBMISSION_IMAGE_APPROVAL_JOB
GROUP BY state;

SELECT failure_code, COUNT(*) AS jobs
FROM SUBMISSION_IMAGE_APPROVAL_JOB
WHERE state IN ('RETRYABLE_FAILURE','REQUIRES_REVIEW')
GROUP BY failure_code;

SELECT storage_area, storage_state, failure_code, COUNT(*) AS objects
FROM IMAGE_OBJECT
GROUP BY storage_area, storage_state, failure_code;

SELECT COUNT(*) AS published_without_approval
FROM SUBMISSION_IMAGE_APPROVAL_JOB j
LEFT JOIN SUBMISSION_APPROVAL a ON a.submission_id=j.submission_id AND a.sake_no=j.result_sake_no
WHERE j.state='COMPLETED' AND a.submission_id IS NULL;

SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits','Innodb_row_lock_time','Innodb_deadlocks');

COMMIT;
