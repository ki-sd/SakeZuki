# OPS-NEXT-05 FINAL 인수인계

## 운영 근거

- 운영자 보고 기준 A1-2 Blue 135, Flyway V32, 활성 SHA `48b6bd2f5b3d464298d93f4dde50609d4cbaa8bb`. PR #99의 최초 등록 도구 및 PR #100의 DEFINER 전환·실행기 갱신이 이어졌다. [PR #99](https://github.com/ki-sd/SakeZuki/pull/99) · [PR #100](https://github.com/ki-sd/SakeZuki/pull/100) · [병합 main CI](https://github.com/ki-sd/SakeZuki/actions/runs/53281884341)
- 신규 실행기 설치 후 HTTPS 복원 검사 실패가 보고됐다. 최초 실패 지점의 응답과 경로가 없으므로 원인은 미확인이다. 후속 복구에서는 정지된 Blue의 Docker DNS 이름을 Nginx 설정 검사가 해석하지 못해 재차단이 실패한 로그를 확인했다. 격리 환경에서 슬롯 IP가 바뀐 뒤 기존 Nginx가 이전 IP를 사용할 수 있음도 재현했다.
- 긴급 복구는 동일 승인과 기존 설치기 검증을 사용했다. 유지보수 아래 writer를 차단하고, 슬롯 시작·직접 readiness 이후 Nginx reload와 이전 worker 종료를 확인한 뒤 HTTPS를 복원했다. 사용자가 보고한 실행 결과의 V32 독립 구조·Flyway·뷰·의존성·호출자 ACL이 일치했다. 사용자 제공 독립 QA는 READY, P0–P3 0건, 실제 Docker/Nginx 4건 통과다. 민감한 원본 증거와 승인지문은 호스트 보호 파일에 보관한다.
- 이 기록 작성 시 실제 V32 서명 등록 결과는 없다. 기존 운영 SHA의 등록을 먼저 마치고 성공 결과를 기록한다. 코드 변경이나 CI 성공을 운영 반영 결과로 해석하지 않는다.

## 적용한 결정과 검증

- OPS-05D 복원 및 승인형 Jenkins DDL 전 복구에서 정지 upstream이 포함된 설정을 먼저 reload하는 순서를 수정했다. 직접 readiness 이후에 동일한 Nginx 구성과 worker drain을 사용한다. 정상 스키마 전환에서도 후보 슬롯 직접 확인을 유지한다.
- HTTPS 유지보수 확인 실패 시에도 writer 재차단을 시도한다. DDL 이후에는 동결과 저널을 보존하고 이전 앱으로 자동 전환하지 않는다. 비민감 HTTPS 진단은 고정된 scope/path만 기록한다.
- 자동 실행기 설치, DNS 전면 개편, 운영 백업 롤백을 이번 수정에 포함하지 않았다. 호스트 root 실행기는 기존 설치·검토 경계에서 갱신한다. 과거 설치 방식과 운영 절차는 기존 문서를 보존했다. [FINAL 설치와 복구](../operations/OPS-NEXT-05C_BOOTSTRAP.md#final-실행기-반영)
- 회귀 테스트는 기존 Docker TLS/Nginx 하네스의 정지 슬롯 DNS·503·재시작과 실제 MySQL writer의 DDL 이후 재차단을 포함한다. 합성 테스트는 gate 확인 실패 경로와 제한된 진단을 다룬다. [Docker Nginx 검증](../../deploy/blue-green/test_nginx_slots.py) · [MySQL 검증](../../deploy/blue-green/test_migration_driver_mysql.py)

## 후속 승인

V32 등록 → FINAL 독립 QA·병합 → 동일 tree 앱 배포 및 root 실행기 설치 확인 → 별도 승인으로 PR #96의 기존 V33과 `tables-v1` 대사 준비 → Jenkins 승인형 실배포·사후 검증 순서다. V33은 [PR #96](https://github.com/ki-sd/SakeZuki/pull/96)과 격리 fixture를 기반으로 하며 이 PR은 V33이나 추천 기능을 변경하지 않는다. 운영 점검 결과와 다음 작업은 각 PR에서 [인수인계](HANDOFF.md), [현재 상태](PROJECT_STATE.md), [결정 기록](DECISIONS.md), [로드맵](ROADMAP.md), [작업 분장](WORKSTREAMS.md)에 반영한다.
