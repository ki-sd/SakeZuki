# SZ-09 CI/CD & Blue/Green Deployment

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af`

[Mermaid](../source/SZ-09_cicd_blue_green_deployment.mmd) · [SVG](../rendered/svg/SZ-09_cicd_blue_green_deployment.svg) · [PNG](../rendered/png/SZ-09_cicd_blue_green_deployment.png)

## 01 · CI에서 발행까지

[.github/workflows/verify.yml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/.github/workflows/verify.yml)의 pull_request는 네이티브 ARM64에서 [build_images.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/build_images.sh)로 빌드와 격리 HTTP·HTTPS 기동을 확인한다. PR 성공만으로 이미지를 발행하지 않는다. 발행 잡은 ki-sd/SakeZuki의 main push, SAKEZUKI_PUBLISH_ENABLED=true, verify·r2-preflight-offline·migration-driver 성공이 필요하다. 이 잡에서 ARM64 빌드·기동 검사를 다시 수행한다.

[publish_images.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/publish_images.sh)는 전체 이력과 체크아웃 SHA, 원격 main 일치를 확인한다. 백엔드와 프런트엔드에 SHA·run ID·attempt를 조합한 태그를 붙여 GHCR에 push한다. 배포 참조는 각 push에서 받은 **digest**다. 두 이미지 모두 발행된 뒤 release-manifest.json에 저장소·실행·시도, SHA, first-parent 커밋 수인 generation, Flyway 디렉터리 Git tree ID, 두 이미지의 revision과 digest를 묶는다. Actions Artifact 이름은 실행·시도별이며 보관은 14일이다.

## 02 · Jenkins가 선택하고 OCI가 실행

- [Jenkinsfile](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/Jenkinsfile)은 동시 빌드를 막고 배포 활성화와 체크아웃 HEAD를 확인한다. [github_gate.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/github_gate.py)의 gate / fetch_release / validate_manifest는 원격 main 끝의 정확한 SHA에 해당하는 최신 verify.yml push 실행과 해당 시도의 필수 잡·발행 성공을 검사한다. 만료되지 않은 Artifact를 받아 Git 이력·tree와 이미지 경로·revision·digest를 대조한다. Jenkins는 검증된 릴리스 JSON을 보관한다.
- [deploy_verified.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/deploy_verified.sh)가 다시 검증한 JSON과 보관본을 비교하고 활성 상태를 확인한다. 이미 활성인 SHA는 종료한다. 같은 migration tree는 일반 배포로 보내고 변경된 tree는 [SZ-10](SZ-10_approval_gated_database_migration.md)으로 분리한다.
- [ssh_release.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/ssh_release.sh)는 고정 호스트 키 검증과 명령 허용 목록을 사용한다. OCI에서 [receive.sh](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/receive.sh)를 전용 계정의 강제 명령으로 설치하는 설계다. status·deploy·plan-migration·apply-migration만 허용한다. 실제 호스트의 설치와 권한은 미확인이다.

## 03 · 일반 슬롯 전환과 복구

[release.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/release.py)의 run / stage / transition과 [slot.yaml](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/slot.yaml)이 기준이다. 최초 시드가 끝난 상태에서 기존 최고 generation보다 높은 릴리스와 같은 migration tree를 요구한다. 반대 슬롯에 digest로 이미지를 내려받고 플랫폼·revision 및 기동 컨테이너 이미지 ID를 확인한다. 두 슬롯은 MySQL을 공유한다. slot_ready는 readiness, 카탈로그 API와 프런트 HTML을 확인한다. slot_policy가 비교하는 가입·OAuth·세션·이미지 검수·추천 등 계약도 맞아야 한다.

| 시점 | 처리 |
| --- | --- |
| 전환 전 | pending 단계와 Nginx worker를 기록한다. staging 실패 시 기존 경로를 확인하고 후보를 정리한다. |
| 전환 후 | upstream 파일 교체, nginx -t와 reload 후 루프백 HTTPS 및 공개 HTTPS 3회로 릴리스 표식·준비 상태·카탈로그·HTML을 확인한다. 성공하면 새 active를 저장하고 이전 worker가 빠진 뒤 이전 슬롯을 중지한다. |
| 예외·중단 | transition 예외 시 recover가 기존 경로 복귀와 재검증을 시도한다. 중단된 pending은 후속 check 등에서 복구할 수 있다. 인식할 수 없는 실제 경로나 파일이면 양쪽을 보존하고 운영자가 확인해야 한다. |
| 수동 rollback | 같은 migration tree의 previous가 있어야 하며 다시 전환 검사를 거친다. 스키마 변경 저널이 남으면 일반 복구를 차단한다. |

[test_hybrid_release.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_hybrid_release.py)의 잘못된 manifest·부분 발행·변경 tree, [test_release.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_release.py)의 전환 실패와 rollback, [test_nginx_slots.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_nginx_slots.py)와 [test_auth_slots.py](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/test_auth_slots.py)의 격리 전환·공유 인증 검사를 정적으로 확인했다. 실서비스의 무중단이나 모든 요청의 성공을 보장하는 측정 결과는 아니다.

## 렌더링 재현

docs/portfolio/v3에서 [B02](../reports/B02.md)의 Cloud 번들 Mermaid 어댑터를 사용한다. Chromium 156.0.8078.79에서 구문과 렌더링을 확인했다. [B06 검수표](../reports/B06.md)를 참조한다.

```bash
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
adapter=$(mktemp --suffix=.cjs)
sed -n '/^const { chromium }/,/^JS$/{ /^JS$/d; p; }' reports/B02.md > "$adapter"
node "$adapter" source/SZ-09_cicd_blue_green_deployment.mmd rendered/svg/SZ-09_cicd_blue_green_deployment.svg flowchart-v2 rendered/png/SZ-09_cicd_blue_green_deployment.png
```
