# 병렬 작업 범위

## 현재 운영 트랙

| 작업 | 상태 | 다음 확인 |
| --- | --- | --- |
| V32 기준 서명 등록 | 독립 비교 증거 확보 · 등록 결과 미확인 | 운영자가 현재 활성 SHA에서 등록 성공 확인 |
| FINAL 복구 결함 보완 | 개발 및 격리 검증 | Draft PR 독립 QA 후 병합, 앱 배포 및 승인된 root 실행기 설치 |
| V33 추천 관측 복원 | 별도 승인 대기 | 위 단계 완료 이후 PR #96의 SQL과 `tables-v1` 재검증 |
| 기타 개발 트랙 | 기존 순서 보존 | 아래 작업 기록을 GitHub 최신 PR과 대조 |

[운영 트랙 상세 및 증거](OPS-NEXT-05_FINAL.md)

## 이전 작업 분장 (보존)

2026-12-12 KST. 실제 진행 상태와 담당은 GitHub의 열린 Issue·PR과 대조한다.

## 진행 중과 착수 예정

| 작업 | 상태 | 다음 확인 |
| --- | --- | --- |
| OCI A1 사전점검·문서 정합화 | 저장소 검토 완료 · 운영 실측 차단 | [사전점검 근거](../operations/OCI_A1_PREFLIGHT.md). 관련 리전·비용·자동 생성·백업 상태를 운영자가 확인한다. |
| OPS-02 하이브리드 CI/CD | 운영 구성 완료 · 실제 발행·Artifact·제한 SSH 확인 | [증설 ADR](../adr/oci-a1-resource-scaling.md) · [Blue/Green 런북](../operations/JENKINS_BLUE_GREEN.md) |
| OPS-03 최초 운영 전환 | V25·Blue 최초 전환 및 CD 활성화 완료 | [운영 결과](../operations/OCI_CICD_RUNTIME.md) · 후속 슬롯 전환 및 롤백 확인 |
| AUTH-NEXT-10 회원 탈퇴·관리자 | 착수 가능 · 정책 승인 대기 | 회원 상태·세션 폐기·데이터 정리 경계를 조율한다. 탈퇴·보존·재가입 정책은 승인 대기다. |
| AUTH-NEXT-11 종합 QA | AUTH-NEXT-10 이후 | 종합 격리 QA 및 공개 활성화 검토. [단계별 완료 기준](AUTH-NEXT-01_DELIVERY.md) |

10B 인증·관리 계약은 [회원 수명주기 기록](AUTH-NEXT-10_MEMBER_LIFECYCLE.md), 10C 정리와 최초 혜택은 [탈퇴 정리 기록](AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)을 따른다. 다음 구현 범위는 10D UI다.

## 구현을 병합한 작업과 기존 검증 기록

| ID / 작업 | 상태 / 담당 | 기준 / 브랜치 / Issue·PR | 수정 영역 / 선행 / 충돌 |
| --- | --- | --- | --- |
| DEV-DOC / 개발 이관 문서 | DONE / 병합 완료 | main / [PR #5](https://github.com/ki-sd/SakeZuki/pull/5) | 공통 문서와 PR 템플릿 / 없음 / 다른 작업의 공통 문서 편집과 조율 |
| DEV-01 / Cloud 기준선 | 부분 검증 · 문서 병합 | main / PR #6 | [환경 확인·검증](CLOUD_SETUP.md#dev-01-cloud-기준선) |
| IMG-01 / 장애·출처 분석 | BLOCKED / 원본 조회 대기 | main / docs/img-01-image-source-analysis | [자료 조사·표본](IMG-01_IMAGE_SOURCES.md) / 승인된 접속 환경 / 운영 데이터 및 소스 수정 없음 |
| IMG-02 / 상품 매핑 | 구현 병합 / 실데이터 확인 대기 | main | Tools·개발 문서 / [PR #8](https://github.com/ki-sd/SakeZuki/pull/8) / [dry-run 계약](IMG-02_PRODUCT_MAPPING.md) |
| IMG-03A / 검증·변환·저장 | DONE / PR #9 병합 | main | Tools·CI / [저장 계약](IMG-03A_IMAGE_STORAGE.md) / 권리 및 운영 적용 별도 |
| IMG-03A-IT / R2 실제 검증 | DONE / Windows 핵심 검증 통과 | main / PR #10 | Tools / [검증 기록](IMG-03A_IT_R2_SMOKE.md) / 읽기 전용 미실행·정리 미확인 |
| IMG-03B-1 / 카탈로그 출처·호환성 | DONE | main / [PR #13](https://github.com/ki-sd/SakeZuki/pull/13) | Backend·Tools·Flyway / [전환 기록](IMG-03B-1_CATALOG_SOURCES.md) |
| IMG-03B-2 / 공통 이미지 처리 모듈 | DONE | main / [PR #14](https://github.com/ki-sd/SakeZuki/pull/14) | Backend·Tools·Gradle·Docker / [모듈 기록](IMG-03B-2_IMAGE_CORE.md) |
| IMG-03B-3 / 이미지 자산·Backend 이미지 제공 | DONE | main / [PR #15](https://github.com/ki-sd/SakeZuki/pull/15) | Backend·Flyway / [V10 자산과 공개 제공](IMG-03B-3_IMAGE_ASSETS.md) |
| IMG-03C / 계획·개인 실행기·파일럿 | 병합 · OCI 파일럿 검증 완료 | main / PR #25·#27·#28·#32 | [개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md) · [OCI 파일럿](IMG-03C_IT_OCI_PREFLIGHT.md#oci-api-실측과-pr-32-최종-qa) |
| AUTH-01B / 초기 운영 소유자 | 병합 · 이전 사용자 제공 운영 기록 있음 | main / PR #35 | [콘솔 발급](AUTH-01B_INITIAL_OWNER.md) · [구 운영 기록](PROJECT_STATE.md#auth-01-운영-가입) |
| AUTH-02 / 일반 가입·체험 | 병합 · 이후 신규 정책 기본값은 AUTH-NEXT-02 | main / PR #37 | [가입·배포 런북](AUTH-02_SIGNUP_AND_DEMO.md) |
| AUTH-NEXT-01 / 인증 후속 설계 | 문서 병합 | main / PR #43 | [정책](AUTH-NEXT-01_POLICY.md) · [설계](AUTH-NEXT-01_DESIGN.md) |
| AUTH-NEXT-04 / 온보딩 | 병합 | main / PR #48 | [온보딩](AUTH-NEXT-04_ONBOARDING.md) |
| AUTH-NEXT-05 / 크레딧 생명주기 | V22 병합 · 운영 신규 지급 활성화 대기 | main / PR #49 | [지급분·복구](AUTH-NEXT-05_CREDIT_LIFECYCLE.md) |
| AUTH-NEXT-03A / 회원 식별 | 병합 | main / PR #47 | [회원 식별 구조](AUTH-NEXT-03A_MEMBER_IDENTITY.md) |
| AUTH-NEXT-03 / 네이버 OAuth | 병합 | main / PR #46 | [구현 및 독립 QA](AUTH-NEXT-03_NAVER_OAUTH.md) |
| AUTH-NEXT-02 / 신규 가입 게이트 | 병합 · 공개 가입 기본값 닫힘 | main / PR #45 | [신규 가입 게이트](AUTH-NEXT-02_SIGNUP_GATE.md) |
| IMG-03D / 운영 병렬 이관 | 병합 · 전체 이관 결과는 사용자 제공 이전 기록 | main / PR #33 | [이관 런북](IMG-03D_OPERATING_IMAGE_MIGRATION.md) · [운영 기록](PROJECT_STATE.md#auth-01-운영-가입) |
| UGC-01 / 제보 스키마·Backend API | DONE | main / [PR #16](https://github.com/ki-sd/SakeZuki/pull/16) | Backend·Flyway / [제보·첨부 API](UGC-01_SUBMISSIONS.md) |
| UGC-02A / 관리자 검수 | DONE | main · PR #17 | Backend·권한·감사 / [검수 API](UGC-02A_ADMIN_REVIEW.md) |
| UGC-02B / 이미지 없는 승인 | 병합 | main / PR #18 | [카탈로그·V9·추천 프로필](UGC-02B_CATALOG_APPROVAL.md) |
| UGC-02C / 이미지 권리·승격 | 병합 | main / PR #19 | [권리·저장·작업 세대·복구](UGC-02C_IMAGE_APPROVAL.md) |
| UGC-03A / 사용자 제보 화면 | DONE | main / [PR #20](https://github.com/ki-sd/SakeZuki/pull/20) | [입력 및 읽기 계약](UGC-03A_SUBMISSION_UI.md) |
| UGC-03B / 관리자 검수 화면 | 병합 | main / [PR #21](https://github.com/ki-sd/SakeZuki/pull/21) | [검수·권리·승인 Worker UI](UGC-03B_ADMIN_REVIEW_UI.md) · [독립 QA 후속](UGC-03B_QA_PR21.md) |
| UGC-04A / 카탈로그 안전장치 | 병합 | main / [PR #22](https://github.com/ki-sd/SakeZuki/pull/22) | [최종 독립 PASS](UGC-04A_QA_PR22.md#최종-독립-검증-및-병합) |
| UGC-04B / 통합 QA | DONE | main / [PR #23](https://github.com/ki-sd/SakeZuki/pull/23) | [장시간 경합 및 운영 전환 리허설](UGC-04B_OPERATIONAL_READINESS.md) |
| UI-01 / 기존 사케 검색 메인 페이지 복원 | DONE | main / [PR #24](https://github.com/ki-sd/SakeZuki/pull/24) | [UI-01 및 별도 백로그](UI-01_SEARCH_HOME.md) |

IMG-03B 및 UGC 작업은 [공통 설계](UGC_CATALOG_ARCHITECTURE.md)를 기준으로 조율한다.

작업 시작 시 직접 수정 영역과 공용 자원(AGENTS·Flyway 버전·DTO·인증/크레딧·환경변수·lockfile·CI·Compose·Jenkins)을 Issue/PR에서 조율한다. 겹치면 인터페이스를 합의하거나 순서를 정한다. 브랜치 하나에 주 개발자 한 명만 쓰며, 빈번한 진행 보고를 위해 이 문서를 매번 수정할 필요는 없다.

## IMG-SOURCE 후속 조사

IMG-SOURCE는 PR #26으로 main에 병합됐다. Antigravity가 별도 환경에서 표본을 실측했고 이용 권리는 확인 대기다. IMG-03C-2B 승인 원장·실행 설계와 조율한다. [조사·재현 및 승인 조건](IMG-SOURCE_GUIDE_IMAGE_RECOVERY.md)

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)

## AUTH-NEXT-06~09 병합 범위

PR #50으로 병합한 [AUTH-NEXT-06 Turnstile 및 어뷰징 방어](AUTH-NEXT-06_TURNSTILE.md)의 변경 경계는 onboarding API, V23, 검증 정책, Blue/Green과 검증 UI다. 보존 기간과 운영 임계값은 승인 대기다.

PR #51로 병합한 [AUTH-NEXT-07 계정 연결·해제 및 복구](AUTH-NEXT-07_ACCOUNT_SECURITY.md)에 V24, 로그인 수단 변경, 독립 QA 및 운영 승인 조건을 기록한다.

PR #52로 병합한 AUTH-NEXT-08은 Refresh·JWT·계정 보안·마이페이지와 V25의 공유 인증 계약을 변경한다. 운영 보존 및 계정 해제 활성화는 승인 대기다. [변경 범위](AUTH-NEXT-08_SESSION_MANAGEMENT.md)

PR #53으로 병합한 AUTH-NEXT-09는 기존 온보딩 프로필, 음식→사케 추천 순서·캐시, 예약 시점의 취향과 관련 UI를 다룬다. AUTH-NEXT-10과 AUTH-NEXT-11의 인수인계 및 운영 활성화 조건은 [개인화 구현 기록](AUTH-NEXT-09_PERSONALIZED_RECOMMENDATION.md)에 둔다.
