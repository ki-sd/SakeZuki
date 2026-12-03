# Impeccable 개발 도구 복원

저장소의 설치 스크립트로 Impeccable 스킬 **4.13.0**과 엔진 **0.1.34**를 복원한다. Codex Cloud에서 환경 게시가 실패해도 작업 셸에서 실행할 수 있다. 실행 파일과 상태는 체크아웃 밖의 개발 캐시에 둔다.

## 설치 및 재사용

1. `git ls-remote --exit-code origin refs/heads/main`으로 최신 원격 SHA를 확인한다. 기존 작업 트리와 미완료 변경을 보존하고 그 SHA에서 만든 별도 작업 공간을 쓴다. [공통 개발 규칙](../../AGENTS.md)
2. 아래 표의 셸에서 작업할 저장소 루트를 연다. Bash와 Python 3.8 이상, Git이 필요하며 새 설치에는 curl도 필요하다.

| 환경 | 셸 | 기본 캐시 상위 경로 |
| --- | --- | --- |
| Codex Cloud | Bash | 복원된 개발 경로가 있으면 `/workspace/sakezuki-dev/impeccable` |
| Codex Local / Antigravity | Linux 또는 macOS Bash (x64·arm64) | `${XDG_CACHE_HOME:-$HOME/.cache}/sakezuki/impeccable` |
| Codex Local / Antigravity on Windows | WSL의 Bash | WSL 내부의 위 로컬 캐시 |

Cloud에 복원된 개발 경로가 없으면 로컬 캐시 기본값을 사용한다. 첫 번째 인수로 체크아웃 밖의 다른 캐시 상위 경로를 지정할 수 있다. 다른 OS·아키텍처의 엔진에는 별도 캐시를 사용한다.

```bash
impeccable="$(bash scripts/install-impeccable.sh)" &&
  "$impeccable" engine-probe
```

정상 설치의 출력은 `impeccable-engine 0.1.34`다. 설치 스크립트는 정상 캐시의 SHA-256, 스킬 파일 및 런처를 재검증하고 같은 경로를 반환한다. 재실행 시 정상 캐시는 다운로드 없이 재사용한다. 손상된 캐시를 발견하면 경로를 보존한 채 중단하므로, 원인을 확인하거나 별도 캐시 경로에서 다시 실행한다. 공식 ZIP과 플랫폼별 엔진의 고정 SHA-256은 [설치 스크립트](../../scripts/install-impeccable.sh)에 있다. [스킬 릴리스](https://github.com/pbakaus/impeccable/releases/tag/skill-v4.13.0) · [엔진 릴리스](https://github.com/pbakaus/impeccable/releases/tag/engine-v0.1.34)

## UI 변경 확인

작업 브랜치의 저장소 루트에서 [DESIGN.md](../../DESIGN.md)를 읽고, 편집할 파일을 `context`에 전달한다. 편집을 마치면 검출기를 실행한다.

```bash
"$impeccable" context --target frontend/components/layout/Header.tsx
"$impeccable" detect --json --changed
```

커밋을 마쳤거나 변경 파일을 직접 지정해야 하면 `detect --json <파일 경로...>`를 사용한다. 종료 코드 `0`은 검출 없음, `2`는 검출 결과 있음이다. 다른 종료 코드는 실행 오류로 보고한다.

별도로 Chromium에서 같은 데이터·상태를 사용해 데스크톱과 모바일 화면을 확인한다. 확인한 경로, 뷰포트, 화면 상태 및 스크린샷을 기록하고 [디자인 기준](../../DESIGN.md#변경-확인)에 따라 전후 차이를 판단한다.

## 다운로드가 실패할 때

설치 스크립트가 출력한 실패 단계와 curl 오류를 기록한다. 공식 GitHub 릴리스의 HTTPS 요청은 릴리스 자산 호스트로 리디렉션될 수 있다. DNS·TLS·HTTP 오류를 구분하고 현재 Cloud 네트워크 정책을 따른다. 환경 밖의 승인된 Codex Local 또는 Antigravity에서 동일 스크립트로 설치·검출을 수행할 수 있다. 도구 실행이 불가능하면 [AGENTS.md](../../AGENTS.md)와 [DESIGN.md](../../DESIGN.md)를 기준으로 diff와 실제 화면을 검수하고 검출기 결과를 미실행으로 남긴다.
