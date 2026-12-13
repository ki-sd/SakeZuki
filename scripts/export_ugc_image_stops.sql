-- 격리 검증 또는 승인된 읽기 역할에서 mysql --batch --raw --skip-column-names 사용.
-- 쓰기를 차단한 신뢰 원본에서 스냅샷 직전 시각을 보수적으로 기록한다.
SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;
SET @ugc_stop_captured=UNIX_TIMESTAMP();
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
SELECT JSON_OBJECT('format','sakezuki-ugc-image-stops','version',2,'captured',@ugc_stop_captured);
SELECT JSON_OBJECT('asset',root_or_asset,'sakeNo',sake_no,'reason',reason_code,
                   'stoppedAt',DATE_FORMAT(stopped_at,'%Y-%m-%d %H:%i:%s.%f'))
FROM UGC_IMAGE_STOP ORDER BY root_or_asset,sake_no;
COMMIT;
