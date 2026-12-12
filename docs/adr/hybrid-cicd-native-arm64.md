# ADR: GitHub Actions ARM64 발행과 Jenkins 배포

## 배경과 결정

PR #42는 OCI Jenkins Controller와 AWS EC2 빌드 Agent를 전제로 구현했다. 사용자에 따르면 EC2 무료 사용 기간이 약 한 달 남았다. 저사양 OCI Controller의 빌드 부담과 EC2 유지비를 피하기 위해 GitHub Actions에서 ARM64 이미지를 빌드·검증·발행하고, 기존 Jenkins는 최신 릴리스 확인과 제한 SSH 요청을 담당한다. OCI A1-2는 digest로 이미지를 내려받아 기존 Blue/Green 엔진으로 전환한다.

| 방식 | 판단 |
| --- | --- |
| EC2 Agent 유지 | 기존 배포 연구와 QA 결과는 보존한다. 장기 구성에서는 EC2 비용과 QEMU·Buildx 운영이 추가된다. |
| OCI Controller에서 빌드 | 별도 빌드 비용은 피할 수 있지만 Controller와 이미지 빌드가 CPU·메모리·디스크를 공유한다. |
| 별도 발행 워크플로 | 권한 분리가 가능하다. `workflow_run`은 PR 검증에서도 시작될 수 있어 이벤트·저장소·실행 주체 및 원본 산출물의 신뢰를 두 워크플로에서 검증해야 한다. |
| 기존 `verify.yml`에 발행 Job 추가 | 채택했다. 같은 main push의 Windows·Ubuntu 검증을 `needs`로 연결하고 발행 Job에만 패키지 쓰기 권한을 부여한다. |

PR과 fork는 읽기 권한의 네이티브 ARM64 스모크를 실행한다. 운영 발행은 해당 저장소의 정확한 main push SHA에서만 가능하며, 기본 발행은 꺼져 있다. 승인된 환경에서 두 이미지가 모두 발행된 뒤 Run ID와 Attempt에 묶인 매니페스트를 업로드한다. 오래된 실행의 일부 이미지가 GHCR에 남아도 Jenkins가 승인할 Artifact가 없으므로 배포할 수 없다. Jenkins는 같은 실행 시도의 필수 Job, Artifact와 체크섬, 이미지 경로·revision·digest, Flyway tree와 배포 순번을 검사한다. 제한 SSH와 운영 호스트의 이미지 확인은 기존 계약을 따른다.

## 비용과 운영 조건

공개 저장소 표준 `ubuntu-24.04-arm`은 4코어, RAM 16 GB, SSD 14 GB를 제공하며 무료다. GitHub Container Registry 이미지 저장과 전송도 현재 무료 정책이다. 이미지 공개 범위는 패키지별로 운영자가 결정한다. Actions Artifact 보존 비용과 빌드 중 임시 공간은 따로 관리한다. 매니페스트는 14일 보관하며 이미지 빌드 캐시는 별도로 내보내지 않는다. [GitHub-hosted runners](https://docs.github.com/en/actions/reference/runners/github-hosted-runners) · [GitHub Packages 비용](https://docs.github.com/en/billing/concepts/product-billing/github-packages) · [GHCR 권한](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry)

## 배치 결과

OPS-03에서 운영자는 별도 OCI E2.1.Micro Controller를 재구축하고, 기존 A1-Creater E2.1.Micro 호스트를 전용 Agent로 전환했다. Controller executor는 0, Agent는 1이다. A1-1에는 Jenkins를 설치하지 않았으며 애플리케이션은 A1-2에 둔다. 전용 Agent의 WebSocket, Pipeline과 읽기 전용 GitHub API를 운영자가 검증했다. 2026-12-12 실제 ARM64 발행과 Artifact 수신, A1-2 V25·Blue 최초 전환 및 Jenkins 자동 배포 활성화를 완료했다. 운영 Job은 이미 활성인 SHA를 정상적으로 건너뛰었다. 실제 후속 슬롯 전환과 호환 롤백은 미검증이다. [운영 실측](../operations/OCI_CICD_RUNTIME.md) · [최초 전환](../operations/OCI_FIRST_CUTOVER.md)
