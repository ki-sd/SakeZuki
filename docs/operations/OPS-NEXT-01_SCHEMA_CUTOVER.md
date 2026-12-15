# OPS-NEXT-01 승인 기반 스키마 전환

기준 main은 `f0215f4862bf029b45a1fff32f7f6995e17951b5`이며 [PR #69](https://github.com/ki-sd/SakeZuki/pull/69)가 병합됐다. 문서상 OCI 기준선은 A1-2 2 OCPU / 12 GiB, OPS-03 Blue, MySQL 8.4.13 및 Flyway V25다. V25 tree는 `710210edf8a6b6644c9186ddcf3966ed7b68631d`, 저장소는 V29다. 실제 OCI 상태와 복구 설정은 읽기 전용 사전점검에서 확인한다. [운영 기준선](OCI_CICD_RUNTIME.md)

## 배포 분기

- 같은 migration tree의 새 릴리스는 기존 SHA·발행 검증, pinned SSH, OCI 잠금과 Blue/Green 전환을 거친다. DB 백업과 운영자 승인 단계는 생략한다.
- 다른 tree는 기존 `deploy`에서 계속 거부한다. 별도 분기를 Jenkins와 OCI 양쪽에서 명시적으로 켜고 운영 사이트의 전환 실행기를 설치한 경우에만 계획 명령을 사용할 수 있다.
- 계획 생성은 배포 잠금 안에서 끝난다. 승인 대기 중 OCI 프로세스와 DB 잠금은 해제된다. Jenkins 단일 배포 Agent 할당은 유지된다. Job 전체 제한은 70분이며 승인 단계는 최대 25분, 호스트 계획은 30분간 유효하다.
- 운영자는 활성·대상 SHA, 순번, DB 식별자와 이력 해시, 적용 버전과 파일 해시, 이미지 digest, 발행 워크플로 회차와 Artifact 해시, 백업·복원·대사·readiness 증적, 유지보수와 복구 조건을 확인한다. 표준 Jenkins Input Step의 submitter allowlist를 사용한다. Jenkins 관리자는 플러그인 권한상 승인 가능하므로 Job과 자격증명 접근을 제한한다.
- 서명 키는 승인 완료 후 별도 단계에만 바인딩한다. 호스트는 계획 ID와 승인자에 대한 HMAC-SHA256을 확인한다. 강제 SSH 키만으로는 승인 서명을 만들 수 없다. 승인 후 정확한 원격 main과 현재 발행 회차, 서버·이력·복구 전제, 순번과 이미지를 재확인한다. 적용 직전에도 main 발행과 DB 이력을 재확인한다. 승인 취소·만료·기준선 변경 시 새 계획부터 시작한다.

## SQL 출처와 권한

OCI 호스트는 고정된 GitHub 저장소에서 main을 내려받고 자체 읽기 전용 토큰으로 발행 Artifact를 검증한다. 보호된 bare 저장소 사용을 전제로 한다. 적용 파일은 확인된 commit에서 Git tree와 blob으로 읽는다. SSH 본문은 제한된 JSON으로 받으며 SQL이나 경로를 받지 않는다. 정규 이름의 `100644` SQL만 허용하고 순번 연속성, 기존 파일의 바이트 동일성, 현재 Flyway 버전·스크립트·체크섬·성공 상태를 확인한다. 실행 기간에만 전용 0700 디렉터리에 SQL을 작성한다.

읽기 전용 점검, 백업, 격리 DB 관리자, 운영 Flyway migrator, 운영 런타임을 각 역할에 맞게 제한한다. 운영 런타임의 기존 DML과 Flyway 검증 권한을 유지한다. DB 작업은 제한된 migrator로 수행하고 애플리케이션과 R2·OAuth·Gemini 자격증명을 전환 실행기에 제공하지 않는다. 백업 파일, 원본 대사 결과, SQL 및 Secret은 OCI 내부 접근 제어에 둔다. Jenkins에는 식별자, 검증 상태와 무결성 해시만 보낸다.

## OCI 실행기 연동 상태

저장소는 배포·승인 제어와 합성 전환 하네스를 제공한다. 실제 사이트의 DB 접속·권한, 백업 위치, 쓰기 배수 및 독립 복구 기록은 현행값 확인과 별도 운영 승인이 필요하다. 운영 실행기 `/etc/sakezuki/migration/driver`는 제공 또는 설치되지 않았다. 운영 실행기 구현·검증 전까지 두 활성화 설정을 false로 둔다. 보호된 실행기가 없으면 새 명령은 계획 생성 전에 실패한다.

실행기는 고정된 단계 인자 하나와 표준 입력 JSON을 받는다. 표준 출력은 아래 JSON 한 건으로 제한한다. 예상된 단계 실패는 비영 종료로 알리고 진단 로그는 비공개로 보관한다. 하위 프로세스의 종료와 별도 DB 실행 잠금도 실행기가 소유한다. 보호된 SQL을 DB 전용 프로세스에 전달할 때 권한을 필요한 디렉터리와 프로세스에만 부여한다.

| 단계 | 적용 조건과 반환 계약 |
| --- | --- |
| `inspect` | 고정 DB의 server UUID를 `database`에, Flyway `[installed_rank,version,script,checksum,success(0/1)]` 전체를 오름차순 `history`에 제공한다. DB 대상과 역할, 지원 MySQL/Flyway 버전, 복구 기록·백업 정책·사이트 설정의 안정적인 SHA-256을 `preconditions`로 제공한다. 변하는 테이블 건수나 타임스탬프는 이 해시에 포함하지 않는다. |
| `rehearse` | 일관된 운영 백업을 새 격리 MySQL에 복원하고 기존 validate, 검증된 SQL 적용, 최종 validate, 도메인 대사, 외부 통신 없는 후보 이미지 readiness를 수행한다. `backup/restore/rehearsal/reconciliation/readiness` 각각 비공개 증적의 SHA-256을 반환한다. |
| `quiesce` | 예약·이미지·탈퇴 작업과 별도 writer를 확인한다. 처리 중 작업의 안전한 종료 또는 실행 차단을 입증한 뒤 `{"writes":"blocked","workers":"drained"}`를 반환한다. |
| `final-backup` | 쓰기가 막힌 뒤 새 백업을 만들고, 무결성 및 복원 전제와 운영 적용 전 대사 기준을 저장한다. `backup/reconciliation`의 SHA-256을 반환한다. 백업 증적에는 실행 ID, 시각과 파일 해시를 결합해 동일한 SQL 데이터의 별도 백업을 구분한다. |
| `migrate` | DB 식별과 권한을 재검증하고 검증된 디렉터리의 SQL만 전용 계정으로 적용한다. 실제 Flyway validate와 백업 기준 대사를 통과하면 `{"validated":true,"reconciled":true}`를 반환한다. |
| `preflight-candidate` | 재기동 전에 보호된 런타임 설정과 DB 역할을 검토하고 미승인 작업과 외부 연동이 시작되지 않을 설정을 확인한다. `{"policy":"approved"}`를 반환한다. |
| `check-candidate` | 실제 슬롯 readiness와 기존 인증·세션·크레딧·카탈로그 스모크, 승인된 기능 상태를 확인한다. `{"compatible":true,"policy":"approved"}`를 반환한다. |

## 최초 설치와 실행 순서

1. 별도 승인 작업에서 정지된 작업과 실제 활성 슬롯을 확인한다. `sudo /opt/sakezuki-release/release.py status`, `df -h`, `df -i`, `free -m`, `docker system df` 및 권한이 제한된 설정으로 작성한 Flyway 읽기 전용 검사로 기준선을 대조한다. 실행 중인 `schema_change`가 있으면 host state 파일을 읽고 장애 절차로 전환한다.
2. 검토된 릴리스 SHA의 설치 파일 목록과 `sha256sum`을 비교한다. `release.py`, `receive.sh`, `slot.yaml`, `migration.py`, `github_gate.py` 및 생성한 Nginx 템플릿을 root 소유로 설치하고 다시 확인한다. `prepare_proxy.py`로 사용자 지정 TLS 설정과 호환되는 템플릿을 만든다. 기존 마운트를 보존하고 별도 승인된 검증에서 `nginx -t`와 HTTPS 유지보수 응답을 확인한다. 옛 receiver는 두 신규 명령을 거부한다.
3. 기존 두 sudoers 항목에 정확한 `/opt/sakezuki-release/release.py plan-migration`과 `/opt/sakezuki-release/release.py apply-migration`만 추가한다. 관리자는 `visudo -c`와 forced command의 거부 동작을 확인한다. SSH 키에 `restrict`와 root 관리 receiver를 유지한다. Docker 그룹 및 임의 명령 권한을 추가하지 않는다.
4. root가 `/var/lib/sakezuki-release/migration`과 `/etc/sakezuki/migration`을 0700으로 설치한다. 보호된 bare 저장소 `git`, 읽기 전용 `github-token`, 32바이트 이상의 무작위 `approval-key`를 설치한다. 비밀 파일은 0600으로 보관한다. Jenkins에서는 동일 키의 Secret file을 `sakezuki-schema-approval-key`로 배포 Job에서만 접근 가능하게 설정한다. 기존 pinned known_hosts와 verify 토큰을 유지한다.
5. Pipeline Input Step과 Credentials Binding을 확인하고, 운영 실행기와 독립 복구 기록·DB 계정 분리·Nginx 유지보수 검증을 마친 후 승인된 설치에서만 `approved_schema_cutover` 및 `SAKEZUKI_SCHEMA_APPROVAL_ENABLED`를 켠다. `SAKEZUKI_SCHEMA_APPROVERS`에 허용 사용자 또는 그룹을 지정한다.
6. 마이그레이션이 포함된 정확한 main 발행을 기다린다. 운영자는 Job이 보여주는 계획 및 내부 리허설 증적을 확인하고 유지보수 창을 승인한다. 별도 빈 restore의 백업 무결성·정합성·readiness를 확인한 다음 승인한다. 권한 또는 설정이 빠졌거나 리허설에 실패하면 정상 배포 gate는 계속 tree 차이를 차단한다.
7. OCI에서는 journal을 먼저 저장하고 Nginx의 503 유지보수 표식을 영속화한다. 기존 Nginx worker를 배수하고 별도 writer를 차단한다. 기존 앱 정지, 최종 백업, DDL 적용·validate·대사 후 후보 슬롯 readiness를 확인한다. 새 라우팅 worker를 준비하고 유지보수를 해제한다. HTTPS/API/프런트와 릴리스 표식 확인 후 새 tree와 순번을 확정한다. 이전 릴리스는 비호환이므로 이전 슬롯 포인터를 비운다. 다음 동일 tree 배포가 정상 확정되어야 새 호환 롤백 대상을 갖는다.

## 실패와 복구

| 관찰 | 운영자 확인 |
| --- | --- |
| 발행·승인·계획 검증 실패 | 새 원격 발행과 기준선을 확인하고 새 계획을 생성한다. |
| `maintenance`, `final-backup` | 쓰기 차단을 유지하고 두 슬롯·writer·백업을 확인한다. DDL 미실행을 이력과 실스키마로 확인한 뒤 별도 승인 절차로 이전 서비스를 복구한다. |
| `ddl-possibly-applied`, `staging`, `switching` | 부분 적용 또는 적용 여부 불명으로 취급한다. 503, 접근 차단과 실제 DB 이력·객체·백업을 확인한다. 검증된 전진 복구를 우선한다. 복원은 별도 데이터 복구 승인, 독립 탈퇴/권리 중단 기록 재적용 및 재노출 검증을 거친다. |
| 프로세스 강제 종료·HTTPS 확인 실패 | `state.json`에 계획 ID·승인자·단계·최종 백업 증적이 남는다. 일반 배포·recover·rollback 모두 거부된다. 후보 슬롯 개방 이후 중단됐다면 활성 route와 스키마를 함께 확인한다. journal과 유지보수 표식은 검증 및 승인 후에만 정리한다. |

`Flyway repair`, DB 역마이그레이션, 운영 백업 자동 덮어쓰기, 비호환 슬롯 자동 기동은 복구 절차에 포함하지 않는다. 이전부터 보존한 독립 탈퇴와 이미지 중단 기록의 watermark를 확인한다. 운영 공용 추천 캐시의 개인정보 감사는 별도 승인 조건이다. 동호스트 백업은 호스트 장애 복구를 보장하지 않는다. [백업·복구 런북](UGC_BACKUP_RECOVERY_RUNBOOK.md)

## 격리 검증과 자원

```bash
python3 -B deploy/blue-green/test_migration.py
python3 -B deploy/blue-green/test_hybrid_release.py
python3 -B deploy/blue-green/test_release.py
python3 -B deploy/blue-green/test_nginx_slots.py
(cd backend && bash ./gradlew --no-daemon bootJar authE2eClasspath)
python3 -B deploy/blue-green/test_v18_cutover.py --v25-backup-restore
```

합성 리허설은 소스 MySQL과 빈 복원 MySQL을 별도 tmpfs에 생성한다. 각각 1 CPU와 800 MiB로 제한하고 V25 덤프의 SHA-256을 확인한다. 버전·체크섬과 회원·소셜·세션·크레딧 지급/예약·추천 스냅샷·기존 공용 캐시·카탈로그·제보·이미지 권리 연결을 대조한다. V29 런타임 부팅과 validate, CREATE TABLE 거부, 합성 부분 DDL 잔존과 실패 이력을 확인한다. 탈퇴·권리 중단 복구를 합성 데이터로 재적용한다. 운영 복원에서는 MySQL 격리 네트워크, 실제 provider 자격증명 없는 앱, 외부 통신 및 백그라운드 작업 차단, 두 DB와 덤프를 동시에 수용하는 디스크·메모리 여유를 별도로 입증한다. 전역 Docker prune은 사용하지 않는다.

Antigravity는 변경 HEAD와 Actions의 SHA 일치, 동일 tree 자동 경로, 위조·만료·DB 변경·재발행 승인 거부, 부분 DDL 이후 journal과 롤백 차단, Nginx 503 지속, 격리 복원 자료를 검증한다. 운영 실행기의 권한·격리·증적과 실제 Jenkins 승인 ACL은 별도 검증 항목이다. 이 항목이 충족될 때까지 운영 실행은 BLOCKED다.
