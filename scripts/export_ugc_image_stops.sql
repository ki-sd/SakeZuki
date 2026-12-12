-- 격리 검증 또는 승인된 읽기 역할에서 mysql --batch --raw --skip-column-names 사용.
SELECT JSON_OBJECT('format','sakezuki-ugc-image-stops','version',1);
SELECT JSON_OBJECT('asset',root_or_asset,'sakeNo',sake_no,'reason',reason_code,
                   'stoppedAt',DATE_FORMAT(stopped_at,'%Y-%m-%d %H:%i:%s.%f'))
FROM UGC_IMAGE_STOP ORDER BY root_or_asset,sake_no;
