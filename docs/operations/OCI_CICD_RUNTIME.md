# OCI CI/CD 운영 현황

운영자 제공 2026-12-12 KST 점검 결과다. GitHub Actions가 ARM64 빌드·발행을 담당하고 Jenkins는 배포를 조율한다. AWS EC2는 장기 운영 구성에서 제외했다.

| 역할 | 운영 구성과 검증 |
| --- | --- |
| Jenkins Controller | 재구축한 OCI E2.1.Micro(x86_64), Ubuntu 24.04 LTS, Java 21, Jenkins LTS 2.580.3, executor 0. RAM 952 MiB / Swap 2 GiB, JVM 128–512 MiB. Nginx 1.24.0 HTTPS·WebSocket 프록시, Jenkins 8080 루프백, 50000 미사용, 전용 NSG·iptables. Certbot 2.9.0 갱신 dry-run 통과. |
| Controller 유휴 실측 | 가용 RAM 375 MiB, Jenkins 메모리 현재 약 366.5 MiB·최대 약 464.6 MiB, Swap 약 301 MiB, CPU idle 98–100%, 재시작 0회. 지속 Swap I/O는 관찰하지 못했다. 관리자 단독 운영이며 가입·익명 접근은 비활성이다. Matrix 권한 설정은 UI 문제로 보류했다. |
| Deployment Agent | 기존 A1-Creater 호스트를 OCI E2.1.Micro(x86_64) 전용 Agent로 재사용했다. RAM 951 MiB / Swap 2 GiB, 가용 디스크 약 38 GiB, Java 21.0.13.1, Git 2.53.0, Python 3.14.4, OpenSSH 10.2p1. 노드·라벨 `sakezuki-deploy-agent`, executor 1, HTTPS WebSocket, 비관리자 계정, Docker 소켓 차단. A1-1에는 Jenkins를 설치하지 않았다. |
| Agent 스모크 | WebSocket, Pipeline, 계정·Docker 소켓 경계, 도구, GitHub 읽기, Workspace 쓰기·삭제와 디스크 기반 TMPDIR 검증 통과. 실행 중 RAM 사용 332 MiB, 가용 618 MiB, Swap 약 27 MiB. 이전 `a1-launcher.service` inactive/disabled 및 관련 정책·동적 그룹 제거는 운영자 보고다. |
| GitHub Credential 스모크 | `sakezuki-github-verify`는 저장소 제한 Fine-grained PAT로 Actions·Contents·Metadata 읽기만 허용한다. 운영자 보고상 만료일 미설정. Run `48923922137` Attempt 1의 main·workflow runs·jobs·artifacts API는 HTTP 200, Ubuntu·Windows 검증은 성공했다. 발행 비활성으로 Artifact는 없었다. |

## 운영 A1-2와 데이터

ARM64, 2 OCPU / 12 GB, Ubuntu 24.04.4 LTS, Docker 29.10.1, Compose 5.8.0이며 운영자 실측에서 가용 RAM 약 10 GiB, Swap 사용 없음, 가용 디스크 약 28 GiB였다. 전환 전 레거시 프로젝트 `sakezuki`는 MySQL 8.4.13, Backend·Frontend·Nginx를 운영했다. 공용 네트워크 `sakezuki_default`, 영속 볼륨 `sakezuki_sakezuki-mysql-data` 및 기존 TLS 마운트를 유지한다. 운영 Compose 입력은 기존 기본·로컬 override·HTTPS 파일 세트다.

전환 전 운영 checkout은 깨끗했으나 Backend·Frontend 이미지에 revision label이 없어 실제 실행 SHA는 미확정이다. 메인·readiness·목록 API는 각각 HTTP 200으로 약 37 / 39 / 141 ms였고, `nginx -t`와 MySQL health 검사를 통과했다. 전환 전 DB는 Flyway V18이며 실패 이력이 없었다. 기존 회원·세션 family·완료 추천이 있고, 활성 예약·크레딧 원장 불일치는 관찰되지 않았다. 상세 건수 및 운영 데이터는 비공개 기록에 남긴다.

## OPS-03: 최초 운영 전환 결과 (2026-12-12 KST)

[PR #56](https://github.com/ki-sd/SakeZuki/pull/56)에서 준비한 [최초 전환 런북](OCI_FIRST_CUTOVER.md)을 기준으로 운영에 적용했다. 아래 결과는 운영자가 제공한 터미널과 Jenkins 실행 로그, GitHub Actions 실행 메타데이터를 바탕으로 한다.

| 단계 | 결과 |
| --- | --- |
| 최초 ARM64 발행 | [main 실행 48936041357, Attempt 2](https://github.com/ki-sd/SakeZuki/actions/runs/48936041357/attempts/2). verify, Windows R2 오프라인 점검, 이미지 발행 모두 성공. 전체 실행 20분 3초, 발행 Job 2분 3초. PR 전용 ARM64 스모크는 main에서 정상 skip. |
| Artifact 전달 | Jenkins 전용 Agent가 실제 ZIP을 다운로드해 SHA-256, 실행 회차, main SHA, 이미지 digest·revision, Flyway tree와 순번을 검증하고 릴리스 JSON을 보관했다. |
| 운영 이미지 수신 | 별도 GHCR 읽기 전용 Classic PAT로 두 digest를 Pull했다. 두 이미지의 linux/arm64 및 revision 일치 확인. Pull 이후 루트 디스크 여유 28 GiB. |
| 배포 권한 | 전용 SSH 계정·별도 키·핀 고정 호스트 키, 강제 명령 및 정확한 두 sudo 명령만 허용. Jenkins Agent에서 상태 명령 허용 및 임의 id 명령 거부를 확인했다. |
| DB 역할 분리 | 기존 스키마 계정은 마이그레이션 및 기존 DEFINER 유지에 사용하고 신규 런타임에는 SELECT·INSERT·UPDATE·DELETE만 부여했다. Backend 환경 파일에서 DB root 비밀번호를 제외하고 root 전용 0600으로 보관한다. 런타임 계정에 TLS를 강제했으며 JDBC는 sslMode=REQUIRED를 사용한다. 인증서 신원 검증까지 적용한 것은 아니다. |
| 실제 데이터 복원 | 보호된 V18 덤프의 체크섬을 확인하고 동일 MySQL 8.4.13 이미지·별도 볼륨·외부 포트 없는 내부 네트워크에서 복원했다. 기존 18개 Flyway 검증, V19–V25 적용(0.866초), 공유 스키마 및 실제 ARM64 Backend readiness UP을 확인했다. 주요 회원·세션·추천·크레딧 테이블 건수가 원본과 일치했다. 운영 API 자격증명 없이 격리 기동했다. |
| 운영 전환 | Nginx 점검 응답, 레거시 앱 정지 및 쓰기 확인 후 최종 V18 백업과 체크섬을 확보했다. V19–V25 7개 적용(1.024초), 25개 검증, 공유 스키마 검사, 주요 데이터 건수 대조 성공. Blue 후보의 readiness·카탈로그·HTML·정적 자산을 확인하고 Nginx를 전환했다. 공개 HTTPS 릴리스 표식 및 엔진 status 검증 성공. |
| Jenkins CD | SCM 기반 운영 Pipeline을 구성하고 배포 플래그를 활성화했다. 최초 실행에서 실제 릴리스 검증 후 활성 SHA와 일치해 `Release is already active`로 재배포를 생략했다. |

### 활성 릴리스 기준선

- 2026-12-12 최초 전환 SHA: [9c0e4bfefe98a0808b50eef98dca5e4d1c1e39fa](https://github.com/ki-sd/SakeZuki/commit/9c0e4bfefe98a0808b50eef98dca5e4d1c1e39fa), generation 91, Blue.
- Flyway V25, migration tree `710210edf8a6b6644c9186ddcf3966ed7b68631d`. 기존 MySQL 볼륨·공용 네트워크·TLS 마운트를 유지했다. 레거시 앱과 리허설 컨테이너는 정지 상태로 보존했다.
- 신규 공개 가입, Turnstile·지급, 계정 보안 변경, 개인화 및 이미지 승인 Worker의 별도 활성화는 이 전환에 포함하지 않았다.

### 구축 중 해결한 문제

- 저사양 Agent의 /tmp tmpfs 용량이 Jenkins 기본 임시 공간 기준보다 작아 노드가 오프라인으로 판단됐다. 전용 계정 소유 디스크 기반 임시 경로를 JVM과 하위 프로세스에 지정했다.
- Jenkins SCM 설정 저장 시 선택하지 않은 Git Repository Browser와 확장 설정까지 제출되어 Stapler JSON 바인딩 예외가 발생했다. 관리자 Script Console에서 같은 GitSCM 및 CpsScmFlowDefinition을 구성해 저장했다. UI 오류의 근본 원인은 미해결이다.

### 남은 운영 과제

최초 시드에는 이전 V25 슬롯이 없다. 실제 Blue→Green 자동 전환과 호환 슬롯 롤백은 다음 실제 호환 릴리스에서 확인하며, 검증만을 위한 커밋은 만들지 않는다. DB 스키마 tree가 달라진 릴리스는 기존 자동 배포 게이트가 차단하므로 수동 전환이 필요하다. 기존 계정의 브라우저 로그인·기록 열람 결과는 별도 기록이 필요하다.

복원 및 운영 전환의 데이터 대사는 주요 테이블 건수 기준이며 전체 행의 동일성까지 확인한 것은 아니다. 운영 덤프는 동일 호스트에 보관되어 있다. 외부 백업·정기 복구, R2 실제 객체 복구, 지속 부하와 당월 비용 확인은 남아 있다. 최초 전환은 점검 중단을 수반했으며 후속 무중단 전환의 운영 실측으로 해석하지 않는다. AUTH-NEXT-10의 정책·설계를 재개할 수 있다. 신규 공개 가입과 지급 등 기능 활성화는 별도 승인 대상이다.
