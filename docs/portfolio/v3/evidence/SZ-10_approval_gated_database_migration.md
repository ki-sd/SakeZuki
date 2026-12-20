# SZ-10 Approval-Gated Database Migration

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[Mermaid](../source/SZ-10_approval_gated_database_migration.mmd) · [SVG](../rendered/svg/SZ-10_approval_gated_database_migration.svg) · [PNG](../rendered/png/SZ-10_approval_gated_database_migration.png)

## 01 · 변경 감지와 리허설

[.github/workflows/verify.yml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/.github/workflows/verify.yml)의 migration-driver 잡은 분리된 MySQL과 Flyway로 실행기를 검증한다. 릴리스는 [SZ-09](SZ-09_cicd_blue_green_deployment.md)와 동일한 main SHA·run·attempt·이미지 digest·migration tree에 묶인다. [deploy_verified.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/deploy_verified.sh)는 활성 tree가 같으면 일반 배포하고, 다르면 일반 배포를 중단한다. 배포 및 스키마 승인 기능이 켜져 있고 승인자 목록이 설정돼야 계획을 요청한다. OCI [release.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/release.py)의 approved_schema_cutover도 필요하다.

[migration.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/migration.py)의 HostMigration.prepare는 미완료 앱 전환이 없는 상태에서 더 높은 generation, 발행 근거, 활성 SQL과 실제 Flyway 이력 일치, 기존 파일을 보존한 추가 버전만 허용한다. **고정 SHA의 [migration_driver.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/migration_driver.py) migration_inputs 조건은 25 ≤ 기존 버전 < 목표 버전 ≤ 29다.** V29 이후 변경은 이 코드로 처리된다고 일반화할 수 없다. 파일 추가 여부만으로 이전 앱의 스키마 호환성이 입증되지는 않는다.

후보 TLS 점검 후 rehearse는 백업을 외부 네트워크가 없는 MySQL에 복원한다. 복원 DB의 루프백을 공유해 기존 SQL validate → 대상 migrate → validate → 이력·보호 데이터·기본값·불변식 대조 → 후보 기동을 수행한다. 원래 기준선을 다시 확인한 뒤에만 활성·대상 릴리스, DB와 이력, 추가 SQL 해시, 증빙 및 만료 시각에 연결된 계획을 만든다.

## 02 · 승인과 쓰기 중단

1. [Jenkinsfile](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/Jenkinsfile)은 migration-plan.json이 있을 때만 계획과 점검 시간을 지정 승인자에게 제시한다. Jenkins 입력 대기는 최대 25분이고 호스트 계획 자체의 유효기간은 생성부터 30분이다.
2. [apply_verified_migration.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/apply_verified_migration.sh)는 발행 결과와 계획의 대상을 재대조하고 계획 ID와 승인자를 서명해 보낸다. HostMigration.execute는 서명·유효기간·활성 상태·발행 근거·DB 이력·대기 SQL·후보 TLS를 재검사한다. 승인 전 리허설 실패나 승인 불일치 시 운영 DDL로 진행하지 않는다.
3. cutover는 schema_change 저널을 저장하고 Nginx를 점검 모드로 전환한다. 기존 worker를 비우고 양쪽 슬롯을 멈춘 뒤 quiesce가 쓰기 계정 재접속을 차단하고 연결·작업 임대를 확인한다. 리허설과 별개로 최종 백업을 생성하고 발행 근거·DB 기준선·만료를 재확인한다.

## 03 · 전용 실행기에서만 변경

| 경계 | 근거 |
| --- | --- |
| 앱 | [slot.yaml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/slot.yaml)에서 Flyway를 활성화해도 Blue/Green 모드의 [BlueGreenConfig.java](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/config/BlueGreenConfig.java) validateOnly는 validate 후 pending 또는 FUTURE 상태가 있으면 기동을 거절한다. |
| 실행기 | [driver](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/driver)가 migration_driver.py를 실행한다. scoped_grants는 runtime을 대상 스키마의 조회·DML로 제한하고 migrator에 별도 DDL 범위를 허용한다. 점검·백업·계정 잠금 역할도 구분한다. 고정 이미지와 읽기 전용 SQL·설정 마운트를 사용하며 운영 경로의 Flyway는 DB 서버 신원을 검증한다. 실제 운영 GRANT는 조회하지 않았다. |
| DDL | 실행 전 ddl-possibly-applied를 영속화한다. 최종 백업·대사 결과·SQL을 재검증하고 전용 Flyway 컨테이너에서 migrate → validate를 실행한다. 예상 이력, 보호 데이터, 기본값과 불변식이 맞아야 적용 증빙을 남긴다. |
| 앱 재개 | preflight-candidate가 적용 결과와 권한·설정을 확인한 뒤 runtime만 다시 허용한다. 후보를 기동하고 정책·이미지·TLS·스모크 검사를 거친다. Nginx 전환 후 previous를 비우고 점검 모드를 해제한다. 내부·공개 HTTPS 확인까지 성공해야 진행 저널을 완료 처리한다. |

**실패 경계**. 전환 중 실패하면 점검 모드 유지를 다시 요청하며 실제 차단 여부를 확인해야 한다. 저널이 남아 일반 배포·이전 슬롯 복귀가 차단된다. MySQL DDL은 부분 반영될 수 있다. 운영자가 적용 이력과 백업을 확인하고 호환 가능한 앱 또는 DB 복구를 판단한다. 자동 repair, down migration, 백업 자동 복원은 이 경로에 없다.

[test_migration.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_migration.py)는 계획 변경·만료·실패 후 이전 슬롯 차단을 다룬다. [test_migration_driver.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_migration_driver.py)와 [test_migration_driver_mysql.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_migration_driver_mysql.py)의 격리 검증은 runtime DDL 거부, V25→V29 리허설·적용, 활성 worker·백업 불일치 차단과 후보 검사를 포함한다. 테스트 코드를 정적으로 확인했으며 운영 권한·실데이터 호환성·복구 시간은 미검증이다.

## 렌더링 재현

docs/portfolio/v3에서 [B02](../reports/B02.md)의 Cloud 번들 Mermaid 어댑터를 사용한다. Chromium 156.0.8078.79에서 구문과 렌더링을 확인했다. [B06 검수표](../reports/B06.md)를 참조한다.

```bash
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
adapter=$(mktemp --suffix=.cjs)
sed -n '/^const { chromium }/,/^JS$/{ /^JS$/d; p; }' reports/B02.md > "$adapter"
node "$adapter" source/SZ-10_approval_gated_database_migration.mmd rendered/svg/SZ-10_approval_gated_database_migration.svg flowchart-v2 rendered/png/SZ-10_approval_gated_database_migration.png
```
