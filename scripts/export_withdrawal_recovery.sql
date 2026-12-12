-- Run on the trusted source while writes are fenced. Save stdout to separately protected storage.
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;
SELECT JSON_OBJECT('kind','header','version',1,'captured',UNIX_TIMESTAMP());
SELECT JSON_OBJECT('kind','withdrawal','member',member_no,'lifecycle',lifecycle_id,
                   'confirmed',confirmed_epoch,'policy',policy_version,'benefit_until',benefit_until,
                   'evidence_until',evidence_until,'target',physical_delete_after_epoch)
FROM MEMBER_WITHDRAWAL ORDER BY member_no;
SELECT JSON_OBJECT('kind','benefit','provider',b.provider,'key_version',b.key_version,'digest',HEX(b.digest),
                   'owner',m.lifecycle_id,'until',b.expires_epoch,'policy',b.policy_version)
FROM SOCIAL_INITIAL_BENEFIT b LEFT JOIN MEMBER m ON m.no=b.active_owner
WHERE b.expires_epoch IS NULL OR b.expires_epoch>UNIX_TIMESTAMP()
ORDER BY b.provider,b.key_version,b.digest;
COMMIT;
