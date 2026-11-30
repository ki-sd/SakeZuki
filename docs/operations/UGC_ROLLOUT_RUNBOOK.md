# UGC 운영 전환 런북

## 전환 판단

운영 활성화와 배포 승인에는 실제 대상의 배포 SHA, Flyway 이력, 백업 보존 위치, R2 버킷별 권한, 가용 용량 및 복구 창 확인이 필요하다. V5는 격리 리허설의 대표 기준선이다. 현재 운영 버전은 승인된 OPS 세션에서 직접 확인한다. OCI A1 ARM64 1 OCPU/6GB의 자원 여유는 운영과 같은 구성을 별도로 검증한다. [격리 리허설](../development/UGC-04B_OPERATIONAL_READINESS.md)

- Go 조건은 같은 후보 SHA의 공식 검증, 승인된 제한 계정, 별도 환경 복원 확인, 쓰기 차단과 작업 임대 확인, 제한 Migrator의 validate, Runtime 공개 읽기·인증·추천·승인 확인이다.
- 임의 Writer 또는 종료되지 않은 이전 세대, 복구 불가 백업, 불일치한 Flyway 이력, 읽을 수 없는 DEFINER VIEW, 권리 없는 공개 연결 및 복구 불가 저장소 결과는 No-Go다. 데이터를 보존하고 [복구 런북](UGC_BACKUP_RECOVERY_RUNBOOK.md)의 판단을 따른다.

## 중단 및 역할 적용

1. 배포 대상과 복구 시점을 기록하고 배치 접수·주기 실행을 멈춘다. 실제 기존 앱에는 전체 유지보수 모드가 없다. 신규 이미지 승인만 차단하려면 이미지 Worker 플래그를 끈 배포가 필요하다. 카탈로그에 쓰기 동결을 적용하려면 승인된 프록시 제한과 Writer 중단을 함께 검증하거나 쓰기 가능한 Backend를 정지한다. Backend 정지는 로그인·공개 API도 중단한다.
2. Worker 신규 claim을 차단하고 종료를 확인한다. 처리 중 작업은 터미널이거나 임대·세대·객체 키가 보존된 상태인지 집계한다. 별도 JVM과 구버전 배치도 종료 대상에 포함한다. 읽기 전용 점검 결과와 백업의 복원 증거를 남긴다. [읽기 전용 점검](../../scripts/ugc-operational-checks.sql)
3. 기존 배치 계정을 잠그고 새 연결이 거부되는지 확인한다. 프로세스 목록의 정확한 계정, 접속 호스트, 스키마 및 배치 소유권을 대조한다. 확인한 연결 ID에만 `KILL CONNECTION <confirmed-id>`를 적용하고 일반 Runtime과 감시 연결이 유지되는지 확인한다. 계정 잠금 전 열린 연결은 종료 전까지 쓰기가 가능하다.
4. [역할 템플릿](../../scripts/catalog-db-roles.sql)의 스키마 역할을 만들고 호스트 제한된 Migrator로 Flyway를 실행한다. 버전·checksum을 validate하고 V9 행, 출처 인덱스, 승인/작업 제약 및 VIEW를 검사한다. 테이블별 Guide·Reader GRANT는 적용된 스키마에 설정한다. 채택한 실행 SHA의 배치에만 새 Guide 자격증명을 주입한다. MySQL 컬럼 권한은 UGC 행을 구분하거나 V9 획득을 강제할 수 없다.
5. Runtime에는 앱 스키마 DML만 제공하고 `SPRING_FLYWAY_ENABLED=false` 및 Worker 비활성을 적용한다. DB → Backend `/api/health/ready` → Frontend/Nginx → 공개 읽기 → 일반 로그인·크레딧·기존 추천 → UGC 텍스트 승인 순서로 확인한다. 권리·STAGING·DELIVERY 접근과 자원 한도가 검증된 이후 승인된 실제 운영 절차에서만 Worker를 활성화한다. Guide preflight와 비충돌/충돌 쓰기 결과를 검증한다.

Jenkins의 현재 흐름은 서버의 `ENV_FILE`을 권한 600인 작업공간 `.env`로 복사한 뒤 Compose를 기동한다. 전환 때 Migrator는 일회성 실행 환경에, Runtime은 서비스 환경에, Guide Writer는 승인 SHA 배치에만 자격증명을 공급하도록 실행 경로를 분리한다. Jenkins에서 비밀값을 명령줄이나 Groovy 보간에 넣지 않고 플랫폼 자격증명 매핑과 작업 종료 후 소유 파일 정리를 사용한다. 현재 배포 파이프라인의 운영 전환은 OPS 범위다.

## DEFINER

기본 경로는 네 VIEW의 DEFINER 이름과 SELECT 권한을 유지하고 마이그레이션 로그인만 잠그는 것이다. 계정의 비밀번호 회전은 기존 VIEW 정의를 유지한다. 계정 제거·권한 회수는 VIEW 실행을 실패시킬 수 있다.

교체가 필요하면 `SHOW CREATE VIEW`와 `INFORMATION_SCHEMA.VIEW_TABLE_USAGE`를 안전한 위치에 보관한다. 새 로그인 잠금 계정에 의존 테이블과 하위 VIEW의 SELECT만 부여한 뒤, 승인된 별도 DDL 실행에서 기존 SQL SECURITY와 SELECT를 보존하며 하위 의존 VIEW부터 교체한다. Runtime으로 권리·첨부·공개 이미지를 확인한다. 실패 시 보존한 정의를 동일한 의존 순서로 복원한다. V1–V14 기존 DDL은 수정하지 않는다.
