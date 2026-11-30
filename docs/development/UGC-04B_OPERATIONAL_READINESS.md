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
| V5 전환 | 기존 V5 시드·합성 회원·크레딧·추천을 덤프하고 별도 V5 스키마에 복원한다. 기존 구계정이 열린 연결을 유지하는 조건에서 ACCOUNT LOCK, 소유 JDBC 연결만 종료, sentinel 보존, 자격증명 회전을 검증한다. 제한 Migrator로 V14 및 validate를 실행하고 Runtime을 Flyway와 Worker 비활성으로 기동한 뒤 격리 Worker를 명시적으로 활성화한다. 복원 V5에는 V6 직전 Backend `1db9b4d1ece9710f42138b01e062634cfeb58226`를 archive에서 빌드하여 읽기 전용 계정 및 Flyway 비활성으로 기동했다. readiness와 공개 상세에 HTTP 200을 확인했다. |
| DEFINER | 기존 네 정의와 실제 의존성을 읽는다. 별도 로그인 잠금 계정에 필요한 SELECT를 주고 변경, 비공개 미리보기·공개 이미지 확인, 기존 정의 복원을 실행한다. |
| 백업·복구 | 파일 기반 Fake Storage와 별도 복원 스키마를 사용한다. DB/객체가 같은 시점에서 공개·회원·승인·추천을 읽고, 누락·손상·권리 철회·미참조 객체는 정상 공개가 거부되는지 본다. |
| Worker | 저장 객체를 원자적으로 만든 뒤 DB 확정 전 테스트 소유 Backend를 강제 종료한다. 복원 DB에서는 비활성으로 먼저 기동하고, 기존 임대가 유효할 때 회수되지 않음을 확인한다. 격리 작업 하나의 만기를 앞당겨 후속 세대와 기존 객체 재사용을 검사한다. 이전 PR의 상세 장애 지점·두 JVM fencing 증거를 재사용한다. |

## 측정 정의와 한계

측정된 처리량에는 공개 목록·상세, 관리자 목록, Mapper 후보, 제출·승인·업로드 및 Guide 트랜잭션 결과가 들어간다. 계측 요청과 승인 작업 폴링은 처리량에서 제외한다. Guide의 의도된 `NAME_COLLISION`은 성공과 별도 계수한다. 예상하지 못한 HTTP 상태나 SQL 오류는 실행을 실패시킨다. 충돌·권리 등 정합성은 종료 후 실제 SQL로 별도 감사한다.

V9 지연은 Tools가 V9 SELECT를 전송한 뒤 응답까지와, 획득 확인부터 트랜잭션 반환까지다. 서버 내부 잠금 시작·해제에서 JDBC 왕복이 포함된다. 큐·연결 풀·힙·JVM RSS는 주기 표본이며 발생한 모든 순간의 최대치를 나타내지 않는다. 부하 스크립트는 로컬 Spring의 직접 HTTP를 사용한다. Nginx 경로 및 HTTPS는 별도의 기존 컨테이너 테스트에서 확인한다. 실제 ARM64 및 R2, 운영 SLA, 실제 운영 SHA·Flyway 및 백업 RPO/RTO는 이 재현으로 확정하지 않는다.

런북과 후속 기준은 [전환](../operations/UGC_ROLLOUT_RUNBOOK.md), [복구](../operations/UGC_BACKUP_RECOVERY_RUNBOOK.md), [Windows Native](UGC-04B_WINDOWS_VALIDATION.md)를 참고한다. [읽기 전용 SQL](../../scripts/ugc-operational-checks.sql)은 승인된 조회 계정에 해당 테이블의 SELECT 권한이 필요하다. 기본 카탈로그 Reader의 범위를 확대하지 않는다.

## Cloud 실측과 판정

장시간 리허설은 구현 `b22ce5d5be47982ca4fcd75ac0c9f31d0417fa34`의 Linux x86_64에서 실행했다. Cloud CPU quota는 논리 CPU 4개 상당이었으며 OCI 후보의 1 OCPU/6GB 제한은 재현하지 않았다. 이후 커밋은 Docker 대상·신호 보호, 독립 복구 단언 및 실측 기록을 포함한다. 공식 회귀와 짧은 복구 스모크의 최종 검증은 PR HEAD의 CI에서 확인한다. 스크립트는 기준·혼합·집중을 **한 실행**에서 이어갔다. 총 1380.9초 동안 13,538건을 계측했고, 예상한 Guide 검수 거부 670건과 성공 12,868건을 분리했다. 예상하지 못한 HTTP·SQL 오류는 0건이다. 의도한 승인 409 및 permit 503은 별도 생명주기·복구 단계에서 검증했다.

| 단계 | 시간(초) | 계측 건수 | Guide 검수 거부 | 처리량(건/초) | 공개 목록 p50/p95/p99(ms) | V9 대기 p50/p95/p99(ms) | V9 점유 p50/p95/p99(ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 기준 | 300.517 | 1290 | 64 | 4.29 | 20.563/56.428/103.89 | 0.443/1.813/3.398 | 13.571/31.505/69.695 |
| 혼합 | 900.305 | 7679 | 381 | 8.53 | 16.77/31.564/49.19 | 0.302/0.682/2.012 | 10.303/18.094/28.291 |
| 집중 | 180.053 | 4569 | 225 | 25.38 | 16.309/27.43/37.591 | 0.299/0.516/1.13 | 10.497/18.427/25.871 |

혼합 단계 실제 텍스트 승인 p50/p95/p99는 14.133/14.159/14.159ms, 이미지 202 접수는 13.765/13.813/13.813ms였다. 완료 상태 폴링 관측은 161.984/316.371/316.371ms였다. MySQL의 행 잠금 대기는 0건과 누적 0ms, 교착 0, 잠금 타임아웃 0, Tools 재시도 0건이었다. 주기 표본의 최대 활성 Worker 큐는 1건이며 관측된 만기 지연 최대는 62.981ms였다.

JVM RSS 표본 최대는 Backend 392.0 MiB, Tools 453.0 MiB다. 표본 구간의 누적 CPU는 각각 52초 및 40초였다. Backend 사용 힙 표본 최대는 110.0 MiB, 연결 풀은 최대 활성 1/10, 대기 0이었다. MySQL RSS 단일 표본은 624,804 KiB였다. 마지막 단계의 MySQL 임시 영역은 271,124 KiB, 합성 객체는 1,140 bytes였다. Nginx·Frontend와 동시 측정한 운영 자원 제한 검증 및 OCI 실제 ARM64 성능은 후속이다.

V5 덤프 3,861,390 bytes의 생성/복원은 0.322/0.629초, V14 덤프 5,309,849 bytes는 0.317/1.094초다. V5에서 보존한 10,337개 추천 프로필의 수치와 기존 카탈로그 PK·외부 키·관계 차이는 각각 0건이었다. V14는 21개 테이블 스냅샷을 동일하게 복원하고 VIEW가 원본 스키마를 참조하지 않는 것을 확인했다. PROCESSING 작업 9은 격리 Worker에서 세대 2로 완료했고 같은 배송 객체를 재사용했다. 작업 8의 RETRYABLE_FAILURE도 복원 후 정상 승격됐다. 원본·복원 스키마의 승인 원장, 출처, 추천 프로필, 권리, 크레딧, 중복, 부분 저장 및 만기 작업 감사 위반은 0이다. 합성 백업과 임시 실행 자원은 제거했다.

공식 Cloud 직접 실행은 JVM 288/288, Chromium 31/31, Frontend 단위 40/40, 하네스 4/4였다. Backend bootJar, TypeScript, Next production build와 npm audit을 확인했다. ESLint 오류는 0, 기존 경고는 3건이다. Cloud 로컬 컨테이너 빌드는 `services.gradle.org` DNS 실패에서 중단됐다. 원격 HTTP/HTTPS 결과는 PR의 동일 HEAD Actions 탭에 남긴다.

이번 격리 검증을 근거로 독립 QA 이후 UGC 기능 개발 종료를 권고한다. 실제 운영 활성화는 OPS의 운영 SHA·스키마 확인, ARM64·R2 실기, 실제 백업/복구 검증, 역할 전환, Windows 후속 및 별도 승인 후 결정한다. Antigravity는 쓰기 동결·지정 세션 종료, 두 JVM의 교차 경합, V14 복원 중 무결성·DEFINER 의존성, 실제 SIGKILL 이후 객체 재사용을 집중 확인할 수 있다. 현재 리허설에서 과거 작업 17에서 관찰된 `PENDING/attempts=0` 간헐 이상은 재발하지 않았다. 당시 원인은 미확정 상태다.

개발 중에는 동일 합성 파일의 중복 업로드 409, 승인 종료 뒤 비공개 미리보기 404, 바이너리 카탈로그 키가 포함된 테스트 스냅샷의 디코딩 오류가 드러났다. 서로 다른 합성 PNG와 검수 대기 항목을 사용하고 MySQL 바이너리 값을 hex로 스냅샷했다. 첫 두 응답은 기존 제품 정책과 일치했고 디코딩은 리허설 하네스의 문제였다. 운영 권한·제품 API·Flyway의 변경은 없다.

별도 신호 검증에서 혼합 부하 스레드 생성 직후 SIGTERM이 들어와 종료 대기가 지연되는 하네스 경쟁을 확인했다. 부하 내부는 SIGINT/SIGTERM을 중단 이벤트로 전달하고 종료 코드를 130으로 정리한다. 시작 경계 회귀는 CI에서 실행하며 실제 Compose 리허설에 SIGTERM을 보내 소유 Docker 프로젝트와 포트 반환도 확인했다. 이 변경은 제품 Worker와 Windows 공식 하네스를 변경하지 않는다.

## 최종 독립 QA와 병합

사용자 제공 Antigravity 최종 판정은 PASS다. 원격에서 [PR #23](https://github.com/ki-sd/SakeZuki/pull/23)의 HEAD `8931677a5c31811520c53cbb9791ae11ecb5d8ff`, 해당 HEAD의 CI 성공, main 병합 SHA `66aec6076307c3fad70b6575fc601eeea74f937b`를 확인했다. UGC 개발 트랙은 이 병합으로 완료됐다. [원격 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46286677400)

운영 점검 SQL과 덤프 리베이스 관련 P3는 OPS 후속으로 이관한다. 실제 운영 전환, 운영 검증과 Windows 실기 조건은 기존 런북을 따른다.
