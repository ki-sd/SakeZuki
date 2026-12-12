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

ARM64, 2 OCPU / 12 GB, Ubuntu 24.04.4 LTS, Docker 29.10.1, Compose 5.8.0이며 운영자 실측에서 가용 RAM 약 10 GiB, Swap 사용 없음, 가용 디스크 약 28 GiB였다. 레거시 프로젝트 `sakezuki`는 MySQL 8.4.13, Backend·Frontend·Nginx를 운영한다. 공용 네트워크 `sakezuki_default`, 영속 볼륨 `sakezuki_sakezuki-mysql-data` 및 기존 TLS 마운트를 유지한다. 운영 Compose 입력은 기존 기본·로컬 override·HTTPS 파일 세트다.

운영 checkout은 깨끗했으나 Backend·Frontend 이미지에 revision label이 없어 실제 실행 SHA는 미확정이다. 메인·readiness·목록 API는 각각 HTTP 200으로 약 37 / 39 / 141 ms였고, `nginx -t`와 MySQL health 검사를 통과했다. DB는 Flyway V18이며 실패 이력이 없었다. 기존 회원·세션 family·완료 추천이 있고, 활성 예약·크레딧 원장 불일치는 관찰되지 않았다. 상세 건수 및 운영 데이터는 비공개 기록에 남긴다.

GHCR 실제 발행, Artifact 다운로드, A1-2 V25 최초 전환과 이후 자동 배포·호환 슬롯 롤백 검증은 대기다. [최초 전환 런북](OCI_FIRST_CUTOVER.md)
