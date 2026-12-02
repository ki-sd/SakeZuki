# IMG-03D 운영 카탈로그 개인 이미지 이관

[PR #32](https://github.com/ki-sd/SakeZuki/pull/32)는 `d82a678225e4b01aa2a0103289dad39932d6f227`로 병합됐다. 실제 OCI 20건·40객체, 소유자 API 20건과 브라우저 소유자 표시·비소유자 미표시는 사용자 제공 실측이다. 새 Run은 실제 운영 인벤토리에서 별도 생성한다. 파일럿 객체·Run은 보존하며 운영 범위에 합치지 않는다. [기존 OCI 증거](IMG-03C_IT_OCI_PREFLIGHT.md)

## 병렬 실행 계약

운영 명령은 Java 프로세스 1개와 최대 2개 작업 스레드를 사용한다. `--threads 1`로 같은 Run을 재개할 수 있다. 기존 CLI와 파일럿 실행은 기존 단일 작업 계약을 사용한다. 운영 실행은 스키마별 MySQL advisory lock, Run 레코드 잠금, 작업별 SKIP LOCKED·lease·세대 검사를 조합한다. 같은 프로세스 식별자의 유효한 lease만 동시에 두 개까지 허용한다. 각 작업의 트랜잭션은 독립 JDBC 연결을 쓴다. 의도 기록과 저장 전환에서 현재 세대를 검사하며 보유한 lease만 갱신한다. 완료된 작업의 상태는 다시 선점할 수 없다. 검증된 STAGING을 재사용하고 R2는 조건부 PUT과 저장 후 해시 검증을 유지한다.

원본 요청은 한 limiter를 공유한다. 실제 시작 간격을 보수적으로 보장하기 위해 직전 요청 응답 헤더 수신 또는 실패 처리 이후 다음 시작까지 적어도 1,500ms를 둔다. DNS·IP 고정, TLS 및 기존 URL·바이트·픽셀 한도를 유지한다. 대기 중인 요청은 시작 직전 중단 및 lease를 다시 검사한다. w400·리다이렉트도 같은 경로를 쓴다. R2는 이 limiter를 기다리지 않는다. 기존 WebP 디코더의 단일 허용량을 보존하기 위해 변환도 한 번에 한 건씩 수행한다. WebP 변환 경합이 유효 이미지의 영구 실패로 기록되는 경우를 합성 테스트에서 확인해 수정했다. 원본 제한 응답·Retry-After·HTML 차단·DNS 또는 전송 오류, 저장 및 정합성 오류는 전체 실행 중단에 연결된다. 이미 허용된 네트워크 호출은 완료할 수 있다. 남은 lease는 만료하거나 명시적 재개 시 새로운 세대에 의해 무효화된다. 이미지 없음(410 제외)과 개별 형식·변환 오류는 실패 원장에 남기며 정상 건을 계속할 수 있다. 실패가 남으면 실행기는 완료 성공을 반환하지 않는다.

OCI의 같은 운영 계정에서 파일럿 UI/이관이 공유하는 호스트 실행 잠금과 활성 격리 UI 확인을 사용한다. 운영 컨테이너를 가드의 정지 대상으로 삼지 않는다. 10초 간격의 세 연속 표본에서 MemAvailable 768 MiB 미만, swap-in 증가 또는 운영 readiness 저하가 관측되면 새 작업을 중단한다. CPU 순간값은 기록한다. 예산은 컨테이너 768 MiB, JVM 최대 384 MiB, CPU 인식 1, CPU shares 128이다. 이 임계 및 ARM64 실제 부하는 운영 실행 전 사용자 확인 대상이다.

`progress.log`에는 작업 스레드·원본 시작·객체 및 요청 시도 이벤트를 추가한다. `progress.json`은 그룹별 상태와 최근 처리량·ETA 표본을 원자적으로 교체한다. 전체 매니페스트는 실행 종료 또는 명시적 보고 시 생성한다. DB의 원본/변환 바이트와 버킷별 키·저장 검증을 대조한다. 조건부 저장의 확인 결과를 CREATED/REUSED로 표시한다. 갑작스러운 종료로 전송과 생성 결과를 확인하지 못한 객체는 UNKNOWN이다. 전송 시도는 과금 집계와 구분한다. 객체를 자동 삭제하지 않는다.

## 운영자 사전조건과 명령

운영 checkout, 기존 파일럿 checkout 및 상태 경로와 분리한 전용 checkout을 사용한다. Java 21 OCI ARM64 Docker 이미지와 tmux, 로컬 Docker 권한을 확인한다. 일반 운영은 기존 서비스에서 유지한다. DB 접근은 loopback `127.0.0.1:3307`의 스키마를 명시하며 서버 인증서에 127.0.0.1 SAN, 확인한 CA와 JDBC VERIFY_IDENTITY가 필요하다. 기존 운영 서버가 이 계약을 충족하는지는 미확인이다. 운영 승인 절차에 따라 V16 이상 Flyway 이력, 활성 실제 소유자 번호와 계정 정체성, 승인 계정·이관 계정 및 전용 읽기 역할을 확인한다. 기존 [이관 역할 SQL](../../scripts/catalog-image-db-roles.sql)과 [계획 역할 SQL](../../scripts/catalog-image-operating-planner.sql)은 스키마를 치환하고 DBA가 별도 승인으로 적용한다. 실행기는 권한이나 스키마를 자동 변경하지 않는다.

기존 운영 MySQL 컨테이너와 승인 스키마를 확인해 일관성 논리 백업을 생성한다. InnoDB `--single-transaction --quick`을 사용하며 백업 동안 운영 DDL을 멈춘다. 비공개 상태 경로, 여유 디스크, 덤프 종료 표식 및 SHA-256을 확인한다. 실제 운영 이관 전에 다른 호스트 또는 격리 MySQL에 복구하고 회원·사케·추천·크레딧·사용자 이미지의 주요 건수 및 참조를 대조한다. 덤프를 운영 DB에 자동 복구하지 않는다.

```bash
tmux new -s img03d
oper() { python3 scripts/manage_catalog_image_operating.py --sudo "$1" "$HOME/img03d-operating-state" "${@:2}"; }
oper configure --database "$OPERATING_SCHEMA" --owner "$VERIFIED_OWNER_NO" --ca "$MYSQL_CA_PATH"
oper preflight
oper backup
oper plan
# plan-review.json의 실제 범위 및 제외 사유와 백업 복구 결과 확인
oper register --approve-scope "$REVIEWED_SCOPE_SHA"
oper run
```

실제 건수 차이는 `plan-review.json`에 나타난다. 유효하지 않은 링크·매핑, 자산 연결 및 이전 작업 예약은 제외 근거를 남긴다. V16 계약의 상한 4,037을 초과하면 자동 절삭 없이 승인 전에 중단한다. 파일럿 소유자 번호를 복사하지 않는다. 명령은 승인 SHA와 백업 해시를 검증한다. STAGING RW·PRIVATE_DELIVERY RW를 각 역할로 한 번씩 비에코 입력한다. 정상 실행 동안 반복 입력이 없다. 백업과 시크릿을 Git, 일반 로그 또는 systemd unit에 넣지 않는다. SSH 연결 해제 후 `tmux attach -t img03d`로 복귀할 수 있다.

다른 터미널에서 같은 함수로 `oper status`, `oper stop` 또는 `oper pause`를 호출할 수 있다. 후자의 두 명령은 안전한 중단 플래그를 남긴다. 중단 원인·쿨다운·잔여 lease와 기존 키를 검토하고 `oper resume --threads 1` 또는 기본 2스레드로 같은 Run을 재개한다. 재개 시 자격증명을 다시 입력한다. 기존 성공 건은 건너뛴다. `oper report`에서 원장과 객체를 검토한다. 최종 자산 조회는 기존 PRIVATE_DELIVERY·Backend RO 계약을 별도 승인 및 기존 운영 배포 절차로 적용한다. 기존 레거시 URL·링크를 삭제하지 않는다. 장애 시 해당 Run을 중단하고 자산 참조·복구를 우선 검토한다.

## 성능과 적용 범위

20건 단일 실행의 전체 환산은 약 3시간 15분–3시간 31분이다. 2스레드 목표 약 1시간 45분–2시간 15분은 미검증 추정치다. 직전 헤더 수신 후 간격을 제외하더라도 4,037번 요청의 시작 간격만 최소 6,054초다. 실측 응답 지연과 fallback·재시도·쿨다운·OCI 1 OCPU 경합은 시간을 늘릴 수 있다. 운영 DB·원본·실제 R2에 이 작업으로 접속하지 않았다.

6건의 합성 요청에 1,500ms 전역 간격을 적용했다. 1,000ms 모의 R2 지연에서는 1스레드 8.510초, 2스레드 8.505초로 유사했다. 2,200ms 지연에서는 각각 13.213초, 9.703초로 2스레드의 경과시간이 약 26.6% 짧았다. 원본 간격이 병목인 경우 추가 스레드의 이득은 작다.

## 검증 재현

- `cd tools && bash ./gradlew --no-daemon test :image-core:test`에서 공유 요청 간격, 429 중단, 동시 WebP 입력, 모의 저장 지연 비교를 실행한다.
- 저장소 루트의 `python3 scripts/test_auth_integration.py`에서 V16 격리 MySQL로 전용 읽기 역할, 4,037건 CLI 승인·큐, 서로 다른 lease 및 모의 R2 겹침을 검증한다. 기존 525건 복구 경로는 첫 JVM을 200건 커밋 후 강제 종료해 새 JVM에서 완료하며, 기존 검증 객체의 재사용을 확인한다.
- `python3 scripts/test_catalog_image_operating.py`, `python3 scripts/test_catalog_image_pilot_run.py`, `python3 scripts/test_catalog_image_pilot_ui.py`로 실행 잠금, 고아 작업 컨테이너 차단, OCI 자원 판정, 계측 파일과 이미지 증거 생성의 회귀를 검사한다.
- 합성 MySQL에서 운영과 같은 논리 덤프 옵션, SHA 및 별도 인스턴스로의 카탈로그·크레딧·이미지 복원을 검증했다. 실제 운영 데이터의 덤프 및 복구 리허설은 운영 선행 조건으로 남는다.

## PR #33 독립 QA 후속

Antigravity Hydrogen은 `1856088841a76f98b805ae6828436e6533389d4f`를 독립 검증해 PASS로 판정했다. P0/P1은 0건, P2는 1건이었다. 독립 Python 오프라인 테스트는 15/15 통과했다. 독립 환경 제약으로 Gradle과 MySQL 통합 테스트는 미실행이었다. [동일 SHA의 기존 GitHub Actions 성공 기록](https://github.com/ki-sd/SakeZuki/actions/runs/46818275376)

P2는 `stream_worker()`의 정규식 오타로 STAGING 이벤트가 `progress.log`에서 누락되고, 매니페스트의 생성 관측값이 `UNKNOWN`으로 남는 결함이었다. 영향 범위는 이벤트 기록과 매니페스트의 관측값이었다. 필터를 수정했고, 합성 Worker 출력과 검증된 원장 표본에서 STAGING 및 PRIVATE_DELIVERY의 `CREATED`·`REUSED`가 로그 및 매니페스트에 반영되는지, 관측 증거가 없는 객체는 `UNKNOWN`으로 유지되는지 확인했다. 회귀 명령은 `python3 -B scripts/test_catalog_image_operating.py`다.

수정 후 운영·파일럿 Python 테스트는 16/16, 하네스 정리·운영 제어를 포함한 CI의 관련 오프라인 Python 테스트는 21/21 통과했다. 실제 운영 DB·R2·원본에는 접속하지 않았다.
