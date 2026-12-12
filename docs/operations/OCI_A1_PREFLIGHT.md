# OCI A1 증설 사전점검

2026-12-12 KST. 기준 `main`은 `c1946a2a867fd8206fd6afe7ffb6ee0396d7347e`다. [증설 ADR](../adr/oci-a1-resource-scaling.md)의 목표는 A1 두 대를 각각 2 OCPU / 12 GB로 순차 증설하는 것이다. 기존 각 1 OCPU / 6 GB는 계획상 사양이다.

## 증설 후 사용자 제공 실측

사용자는 A1-1·A1-2 각각 2 OCPU / 12 GB 증설과 A1-Creater 중지·부팅 자동 실행 비활성화를 확인했다. 아래 수치는 A1-2에서 2026-12-12 01:48 KST 부근에 채집한 유휴 상태의 사용자 SSH 기록이다.

| 항목 | A1-2 실측 |
| --- | --- |
| CPU | aarch64 / Neoverse-N1 2코어, idle 98–100%, load 0.11 / 0.10 / 0.09 |
| 메모리 | Docker 기준 약 11.65 GiB, 가용 약 10 GiB, Swap 2 GiB 중 사용 0 B, 최근 OOM 미발견 |
| 디스크·도구 | 루트 48 GiB 중 여유 28 GiB, inode 사용률 8%, Docker 29.10.1, Compose v5.8.0 |
| Backend / Frontend | 376.1 / 124.2 MiB, CPU 0.11% / 0.00% |
| MySQL 8.4 / Nginx | 517.8 / 12.67 MiB, CPU 2.89% / 0.00% |

네 컨테이너는 재기동 후 실행 중이었고 MySQL은 healthy였다. 프로젝트 `sakezuki`, 네트워크 `sakezuki_default`, MySQL 볼륨 `sakezuki_sakezuki-mysql-data`, Nginx 80/443, MySQL 루프백 3307을 확인했다. Redis·Jenkins는 A1-2에서 실행 중인 항목이 없었다. Build Cache 10.64 GB 중 9.313 GB가 회수 가능하다고 표시됐으며, 캐시와 IMG-03C 파일럿 컨테이너 7개 및 별도 DB 볼륨은 보존한다.

운영자가 후속 점검에서 A1-2 HTTP·readiness·목록 API와 운영 Flyway V18, Controller·Agent 자원을 확인했다. 이미지 revision, 당월 테넌시 사용량, 백업 복구와 두 슬롯 동시 기동·배포 피크는 확인 대기다. [최신 운영 실측](OCI_CICD_RUNTIME.md)

## 증설 전 점검 기록

| 항목 | 판정 | 확인 범위 |
| --- | --- | --- |
| 테넌시 전체 A1 인벤토리 | BLOCKED | Cloud 세션에서 승인된 OCI CLI 프로필 또는 운영 SSH 접속 구성을 확인하지 못했다. 관련 리전·컴파트먼트 전체와 인스턴스 상태를 확인해야 한다. |
| 실제 Shape·OCPU·메모리·볼륨 | BLOCKED | A1-1·A1-2의 실제 Shape, 용량, 부트·블록 볼륨 및 연결 상태는 미확인이다. |
| 당월 누적 사용량과 비Compute 비용 | BLOCKED | OCPU-hours, GB-hours, 종료·삭제 이력과 별도 비용은 콘솔 증적이 필요하다. |
| 증설 후 예상 사용량 | PASS (31일 모델) / BLOCKED (당월 예상) | 744시간에 2,976 OCPU-hours와 17,856 GB-hours를 사용한다. 잔여량은 24 OCPU-hours와 144 GB-hours로 각 0.8%다. 당월 누적값과 증설 시각은 미확인이다. |
| Compute 서비스 한도 | BLOCKED | 해당 리전·가용성 도메인의 Shape 관련 한도와 남은 양, 컴파트먼트 쿼터를 확인해야 한다. |
| 물리적 가용 용량 | NOT RUN | 서비스 한도와 별개다. 실제 변경, 인스턴스 생성 및 용량 예약은 수행하지 않았다. |
| A1 자동 생성 | BLOCKED | 과거 구성 이력은 사용자 제공이다. 현재 `a1-launcher.service`, timer, cron 및 외부 실행기 상태는 미확인이다. |
| 서버 리소스 기준선 및 서비스 배치 | BLOCKED | OS·아키텍처, 사용률, 컨테이너, Jenkins 배치 및 다른 서비스는 실측하지 못했다. 저장소 구성에서 SakeZuki 인증 상태는 MySQL JDBC를 사용한다. |
| 데이터 보존 및 복구 | BLOCKED | 부트·데이터 볼륨, 운영 백업의 최신성과 복구 증적은 미확인이다. 저장소에는 [백업·복구 런북](UGC_BACKUP_RECOVERY_RUNBOOK.md)이 있다. |
| Blue/Green 리소스 검토 | PASS (설정·계산) / NOT RUN (OCI 검증) | 아래 슬롯 상한과 배포 전 리소스 검사만 대조했다. OCI ARM64 기동, 부하 및 실제 전환은 운영 승인 이후에 검증한다. |

## 운영자가 콘솔에서 확인할 항목

1. **인벤토리와 한도.** 가입한 관련 리전을 각각 선택하고 **Compute → Instances**에서 루트를 포함한 접근 가능한 모든 컴파트먼트를 확인한다. A1의 상태, Shape Configuration, OCPU·메모리, 가용성 도메인과 연결 볼륨의 상태·크기를 기록한다. 목록 권한이 빠진 범위는 따로 적는다. **Limits, Quotas and Usage**에서 Compute의 A1 OCPU·메모리 한도, 현재 사용량과 가용량을 확인하고 컴파트먼트 쿼터를 대조한다. 물리적 용량은 OCI에서 제공하는 가용성 정보가 있을 때 그 확인 시점과 범위를 기록한다.
2. **비용과 사용량.** **Billing & Cost Management → Cost Analysis**에서 이번 청구월과 테넌시 전체를 선택한다. Compute의 Ampere A1 CPU·메모리 SKU별 사용 단위를 확인하고 필요하면 **Cost and Usage Reports**에서 OCPU-hours와 GB-hours를 각각 합산한다. 리전·컴파트먼트·리소스로 분류해 현재 목록에서 사라진 종료·삭제 인스턴스나 자동 생성 이력을 확인한다. 요금이 0인 사용량도 합산하고 보고서의 과금 대상 기간, 최신 집계 종료 시각, 시간대, 지연을 기록한다. 같은 기간의 부트·블록 볼륨, 백업과 데이터 전송 비용도 따로 확인한다.
3. **월말 계산.** 각 증설 시각을 가정하고, OCPU와 메모리 각각에 대해 `집계 완료 누적 + 집계 종료 이후 현재 사양 구간 사용량 + 증설 이후 월말까지 구간별 사용량 + 그 외 A1 예상 사용량`을 계산한다. 구간 사용량은 인스턴스별로 `해당 구간의 OCPU 또는 GB × 운영 시간`이다. 이미 집계에 포함된 사용량을 다시 더하지 않는다. 청구월 경계와 집계 지연을 반영하고 무료 한도 3,000 / 18,000과 대조한다. 누적값을 확인하기 전에는 예상 요금을 확정할 수 없다.
4. **자동 생성과 서버 검증.** 승인된 운영 접속에서 `systemctl list-unit-files`, `systemctl list-timers --all`, `systemctl is-active a1-launcher.service`와 운영 계정의 cron 등록을 확인한다. 관련 스크립트와 외부 자동화는 운영자가 실행 위치와 스케줄을 대조한다. 활성 상태면 증설을 보류한다. 서버마다 `uname -m`, `/etc/os-release`, `uptime`, `vmstat 1 5`, `free -h`, `swapon --show`, `df -h`, `df -i`, `docker ps`, `docker stats --no-stream`으로 기준선을 수집한다. Backend·Frontend·MySQL·Nginx, Jenkins Controller·Agent, Redis 및 공존 서비스를 배치와 실제 사용 여부 기준으로 확인한다.
5. **데이터 및 복구.** 승인된 볼륨 메타데이터와 최근 백업의 복원 검증 결과를 대조한다. 운영 DB 내용이나 환경 변수 원문을 수집하지 않는다. 추가 백업과 비용 알림 생성은 별도 승인 대상이다. 캡처에 나온 계정·리소스 식별자와 비공개 사용량 상세는 운영 기록에만 남긴다.

## Blue/Green 리소스 검토

[슬롯 Compose](../../deploy/blue-green/slot.yaml) 기준 Backend는 1,200 MiB, Frontend는 384 MiB가 상한이다. Backend JVM 힙 비율은 60%, Hikari 풀 상한은 슬롯당 10개다. 단일 슬롯의 앱 메모리 상한 합은 1,584 MiB, 두 슬롯이 겹치면 3,168 MiB이며 두 풀의 연결 상한 합은 20개다. Compose에 슬롯별 CPU 상한은 없다. 공용 MySQL과 Nginx, OS·Docker, 같은 머신의 Jenkins 및 기타 서비스는 이 합계에 추가된다.

[릴리스 사전점검](../../deploy/blue-green/release.py)은 후보 시작 전에 `MemAvailable`과 릴리스 경로·Docker 데이터 디렉터리의 가용 공간을 확인한다. [예시 설정](../../deploy/blue-green/config.example.json)은 가용 메모리 1,900 MiB, 각 경로의 가용 디스크 4,096 MiB를 요구한다. 이 수치는 저장소 예시 시작 기준이다. 2 OCPU / 12 GB 목표에서 공존을 검토할 수 있지만, 정상 시 활성 슬롯과 공용 서비스의 실제 자원 사용량, 배포 시 동시 기동과 이미지 풀·압축 해제의 피크를 실측해야 수용 여부를 판단할 수 있다. ARM64 이미지 빌드는 별도 Agent에서 계획한다. [Blue/Green 런북](JENKINS_BLUE_GREEN.md)

## 운영 전환 착수 조건과 후속 기록

Controller와 Agent의 연결은 운영자 검증을 마쳤다. 최초 전환은 실제 발행, 운영 백업 복구, V25 적용 및 승인 확인을 거친다. OCI 당월 사용량·비용과 A1-1 실측은 운영 후속 확인에 남긴다. 격리 ARM64 검증과 별도로 A1-2의 전환 피크 및 실패·복구 결과를 기록한다. [하이브리드 운영 런북](JENKINS_BLUE_GREEN.md)
