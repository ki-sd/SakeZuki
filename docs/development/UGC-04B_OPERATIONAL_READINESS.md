# UGC-04B 통합 검증 및 운영 복구 리허설

기준 main은 `aed0f22166849fd8b3a67f96510a517ecd869b55`다. 병합된 PR #22의 Antigravity 최종 PASS를 재사용한다. 그 독립 Chromium은 26/31이었으며, Codex 31/31 두 차례와 원격 성공은 별개다. 승인 아키텍처와 Flyway V1–V14는 그대로다. 제품 기능 개발 종료와 실제 운영 활성화는 별도 판정으로 기록한다. [선행 독립 QA](UGC-04A_QA_PR22.md#최종-독립-검증-및-병합)

## 재현 경로

```sh
(cd backend && bash ./gradlew --no-daemon authE2eClasspath)
(cd tools && bash ./gradlew --no-daemon ugcOperationalClasspath)
python3 -B scripts/test_ugc_operational.py
python3 -B scripts/test_auth_integration.py --e2e
```

운영 리허설은 Linux의 별도 Compose 프로젝트, MySQL 3314와 Spring 8314, 불변 접두사의 격리 스키마, 임시 파일을 사용한다. 테스트 JVM과 데이터 도구는 로컬 주소·포트·스키마를 검증한다. 실제 수집기와 외부 API는 연결하지 않는다. 공식 브라우저 검증은 별도 MySQL 3308, Spring 8081, Next 3001의 기존 하네스를 사용한다. CI의 운영 스모크는 `--seconds 2 3 2`로 권한·객체·백업·재기동 경로를 검증한다. 장시간 부하의 기본은 300/900/180초 단일 실행이다.

| 검증 | 증거와 범위 |
| --- | --- |
| 사용자 생명주기 | 공식 Chromium은 실제 Next·Spring·MySQL·Fake Storage, 별도 리허설은 실제 HTTP와 사용하는 SQL을 검증한다. 텍스트 승인과 재생, 공개 전 격리, 불변 리비전 보완·재제출, 합성 이미지 비공개 미리보기·권리·202 및 승격, 재시도 및 권리 철회를 포함한다. |
| 카탈로그·추천 | 별도 Tools JVM은 실제 `CatalogTransaction` 및 세 Repository를 사용한다. 양방향 이름 충돌과 재수집·개명을 확인한다. 추천 후보는 실제 MyBatis, 유료 추천은 준비한 캐시와 실제 원장 경로를 사용한다. Gemini 호출이 발생하는 새 캐시 생성과 실제 OAuth 왕복은 OPS 범위다. |
| V5 전환 | 기존 V5 시드·합성 회원·크레딧·추천을 덤프하고 별도 V5 스키마에 복원한다. 기존 구계정이 열린 연결을 유지하는 조건에서 ACCOUNT LOCK, 소유 JDBC 연결만 종료, sentinel 보존, 자격증명 회전을 검증한다. 제한 Migrator로 V14 및 validate를 실행하고 Runtime을 Flyway와 Worker 비활성으로 기동한 뒤 격리 Worker를 명시적으로 활성화한다. 과거 V5 전용 앱 바이너리 기동은 별도 호환 검증이 필요하다. |
| DEFINER | 기존 네 정의와 실제 의존성을 읽는다. 별도 로그인 잠금 계정에 필요한 SELECT를 주고 변경, 비공개 미리보기·공개 이미지 확인, 기존 정의 복원을 실행한다. |
| 백업·복구 | 파일 기반 Fake Storage와 별도 복원 스키마를 사용한다. DB/객체가 같은 시점에서 공개·회원·승인·추천을 읽고, 누락·손상·권리 철회·미참조 객체는 정상 공개가 거부되는지 본다. |
| Worker | 저장 객체를 원자적으로 만든 뒤 DB 확정 전 테스트 소유 Backend를 강제 종료한다. 복원 DB에서는 비활성으로 먼저 기동하고, 기존 임대가 유효할 때 회수되지 않음을 확인한다. 격리 작업 하나의 만기를 앞당겨 후속 세대와 기존 객체 재사용을 검사한다. 이전 PR의 상세 장애 지점·두 JVM fencing 증거를 재사용한다. |

## 측정 정의와 한계

측정된 처리량에는 공개 목록·상세, 관리자 목록, Mapper 후보, 제출·승인·업로드 및 Guide 트랜잭션 결과가 들어간다. 계측 요청과 승인 작업 폴링은 처리량에서 제외한다. Guide의 의도된 `NAME_COLLISION`은 성공과 별도 계수한다. 예상하지 못한 HTTP 상태나 SQL 오류는 실행을 실패시킨다. 충돌·권리 등 정합성은 종료 후 실제 SQL로 별도 감사한다.

V9 지연은 Tools가 V9 SELECT를 전송한 뒤 응답까지와, 획득 확인부터 트랜잭션 반환까지다. 서버 내부 잠금 시작·해제에서 JDBC 왕복이 포함된다. 큐·연결 풀·힙·JVM RSS는 주기 표본이며 발생한 모든 순간의 최대치를 나타내지 않는다. 부하 스크립트는 로컬 Spring의 직접 HTTP를 사용한다. Nginx 경로 및 HTTPS는 별도의 기존 컨테이너 테스트에서 확인한다. 실제 ARM64 및 R2, 운영 SLA, 실제 운영 SHA·Flyway 및 백업 RPO/RTO는 이 재현으로 확정하지 않는다.

런북과 후속 기준은 [전환](../operations/UGC_ROLLOUT_RUNBOOK.md), [복구](../operations/UGC_BACKUP_RECOVERY_RUNBOOK.md), [Windows Native](UGC-04B_WINDOWS_VALIDATION.md)를 참고한다. [읽기 전용 SQL](../../scripts/ugc-operational-checks.sql)은 승인된 조회 계정에 해당 테이블의 SELECT 권한이 필요하다. 기본 카탈로그 Reader의 범위를 확대하지 않는다.
