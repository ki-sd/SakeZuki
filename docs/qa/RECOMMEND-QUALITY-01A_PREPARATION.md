# RECOMMEND-QUALITY-01A Gemini 비교 평가 사전 준비

검토일 **2026-12-13 (KST)**. 기준 `main`은 [8046e94](https://github.com/ki-sd/SakeZuki/commit/8046e94f71121aa07139bc33b6b420105b023107), 스키마는 V29다. [PR #63](https://github.com/ki-sd/SakeZuki/pull/63)과 [PR #64](https://github.com/ki-sd/SakeZuki/pull/64)는 병합됐다. #64 최종 HEAD는 `a84f19ecbf2ded2619698ee9dddfb83268dfe693`이고 [최종 CI](https://github.com/ki-sd/SakeZuki/actions/runs/49109112774)와 사용자 제공 독립 QA는 PASS였다. 병합 후 main CI는 [별도 실행](https://github.com/ki-sd/SakeZuki/actions/runs/49111061595)으로 추적한다. 선행 통합·모의 검증과 품질 워크시트를 재사용했다. [AUTH-NEXT-11 출시 준비](../development/AUTH-NEXT-11_RELEASE_READINESS.md) · [블라인드 워크시트](AUTH-NEXT-11_GEMINI_EVALUATION.md)

| 판정 항목 | 상태 |
| --- | --- |
| 공급자 정책 검토 | **CONDITIONAL**. 공개 조건 확인, 평가 프로젝트와 실제 적용 조건 확인 대기 |
| 외부 전송 데이터 검토 | **CONDITIONAL PASS**. 신규 정제 경계 검증, 레거시는 검토한 합성 입력과 안전한 카탈로그로 제한 |
| 평가 실행 환경 | **BLOCKED**. 오프라인 준비 완료, 평가 전용 데이터셋·프로젝트와 요청별 예산 통제 미구성 |
| 실제 Gemini 호출 | **NOT RUN** |
| 실제 Gemini 평가 승인 | **BLOCKED**. 아래 실행 전제와 비용·호출 승인 대기 |
| 코드 병합 | **NOT REQUIRED**. 평가 준비 문서와 루프백 회귀 테스트이며 추천·운영 코드는 동일 |
| 운영 마이그레이션 / 신규 추천 기능 활성화 / 공개 서비스 활성화 | **BLOCKED / BLOCKED / BLOCKED** |

## 연동과 재시도

| 항목 | 저장소 기본값 및 조사 결과 |
| --- | --- |
| API | API Key 방식 Gemini Developer API. Google Gen AI Java SDK가 `POST https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent`를 호출한다. REST 비스트리밍, 키는 `x-goog-api-key` 헤더. |
| 의존성 | Spring AI Google GenAI 2.0.1, `com.google.genai:google-genai:1.65.0` (Gradle runtimeClasspath), OkHttp. |
| 모델·온도 | 두 추천 경로와 두 방향이 같은 `ChatClient.Builder`를 쓴다. 모델 `gemini-3.5-flash-lite`, 온도 0.4. 표준 설정 `SPRING_AI_GOOGLE_GENAI_CHAT_MODEL`, `SPRING_AI_GOOGLE_GENAI_CHAT_TEMPERATURE`를 덮어쓸 수 있다. 온도와 모델은 신규 공용 평가 namespace의 계약에 포함된다. 별도 모델이면 비용·캐시·실험 기준을 다시 설정한다. |
| 구조화 출력 | 네 호출 모두 provider JSON Schema와 Spring AI `validateSchema()`를 사용한다. 식별자·등급·근거·개수의 서비스 검증이 별도로 적용된다. 승인용 평가 도구에서도 이 경로를 사용한다. |
| 출력·thinking·안전 | 프로젝트는 `maxOutputTokens`, thinking level/budget, safety settings, Search Grounding 또는 기타 도구를 지정하지 않는다. 출력·thinking·안전의 유효 모델 기본값과 한도는 평가 전에 확인한다. 애플리케이션 공용 평가 캐시는 Google 컨텍스트 캐시와 독립적이다. |
| 타임아웃 | 앱의 명시적 Gemini 요청 시간 제한이 없다. SDK 1.65.0 기본 OkHttp connect/read/write timeout은 0으로 초기화하며 `HttpOptions.timeout` 미설정 시 명시적 전체 호출 제한도 없다. 크레딧 예약 만료는 요청 타임아웃으로 작동하지 않는다. |
| 재시도 | SDK 기본 최대 5회 시도. 재시도 HTTP 상태 408·429·500·502·503·504, 연결 실패 경로는 전송 시작 지점에서 집계한다. Spring AI는 transient 예외 등에 RetryTemplate을 적용한다. 설치 버전은 기본 `maxAttempts=10`을 `maxRetries`에 넘긴다. 스키마 검증 advisor에도 기본 `maxRepeatAttempts=3` 재호출 경로가 있다. 루프백에서 200 응답의 숫자 필드를 `null`로 반복 반환했을 때 분석 1건이 HTTP 4회로 늘었다. 다른 예외의 조합은 확인하지 않았으므로 설정값만으로 전체 요청 수를 확정하지 않는다. |
| 생성 보호 | `GenerationGuard`의 JVM당 비대기 1개와 `SharedGenerationBudget`의 DB named lock으로 두 슬롯의 생성 경쟁을 제한한다. 기본 일일 생성 시도 한도 100건(UTC), 일반 HIT에서는 생성 시도와 공급자 요청 0건. 생성 시도는 공급자 전송 횟수와 구분한다. |
| 테스트·운영 | 기존 MySQL 통합 테스트는 Gemini 서비스 mock을 사용한다. 이번 새 테스트는 Java SDK를 127.0.0.1의 모의 서버에 연결하고 가짜 키를 사용한다. 실제 운영 모델·버전, 유효 옵션·timeout·retry, 프로젝트 청구·한도, 키 유형과 제한, 송신 지역·처리 리전은 **UNKNOWN**이다. |

[앱 설정](../../backend/src/main/resources/application.yaml) · [Gemini 호출 코드](../../backend/src/main/java/com/sakezuki/backend/recommend/service/GeminiRecommendServiceImpl.java) · [공용 평가 계약](../development/RECOMMEND-NEXT-01B_CANDIDATE_RANKING.md) · [GenerateContent REST 공식 문서](https://ai.google.dev/api/generate-content)

## Google 공개 정책과 약관

아래는 2026-12-13 KST에 공식 URL의 공개 문서로 확인한 조건이다. 계정의 계약·리전·가격은 승인 직전에 다시 확인한다.

| 항목 | 확인 결과와 적용 범위 |
| --- | --- |
| 무료 Developer API | 무료 입력·응답은 Google 제품과 ML 기술의 제공·개선·개발에 사용될 수 있고 사람의 검토가 가능하다. 민감 정보, 기밀, 개인정보를 보내지 않는다. EEA·스위스·영국에서는 무료 할당량에도 유료 데이터 사용 조항이 적용되며, 그 지역 이용자에게 API Client를 제공하는 경우 유료 서비스 조건을 충족해야 한다. [추가 서비스 약관, 2026-03-23 시행](https://ai.google.dev/gemini-api/terms) |
| 유료 Developer API | 입력·출력을 제품 개선에 사용하지 않는다고 명시한다. 프롬프트·응답은 데이터 처리 부속 약관 적용, 계정·청구·기술 메타데이터에는 별도 조항이 적용된다. Developer API의 실제 결제 프로젝트와 활성 Cloud Billing 연결을 확인한다. 소비자 Gemini 구독은 Developer API 결제 프로젝트와 별개다. [약관](https://ai.google.dev/gemini-api/terms) · [Google DPA](https://business.safety.google/processorterms/) |
| 보존·인적 검토·위치 | 공식 악용 모니터링 문서는 악용 방지·보안·법적 목적의 프롬프트·맥락·응답 보존을 55일로 설명한다. 플래그된 내용의 승인된 인력 검토도 가능하다. 55일은 해당 모니터링에 관한 설명이다. 전체 처리·보존 기간과 프로젝트별 예외, 계정 삭제 시 처리 조건은 확인이 필요하다. 약관상 유료 데이터는 Google 또는 그 대리 시설이 있는 국가에서 일시 저장·캐시될 수 있다. KR 저장을 전제하지 않고 국외 이전 고지·계약·권리 대응을 운영 검토에 남긴다. [악용 모니터링](https://ai.google.dev/gemini-api/docs/usage-policies) · [약관](https://ai.google.dev/gemini-api/terms) |
| 지역·연령·주류 | 지원 지역 목록에 대한민국이 포함된다. 송신 주체와 서비스 이용자의 지역 조건을 각각 확인한다. API 이용자는 18세 이상이며, API Client는 18세 미만을 대상으로 하거나 그들이 접근할 가능성이 있는 서비스에 사용할 수 없다는 조항이 있다. 불법 규제품 거래를 돕는 사용은 금지된다. 성인 대상 편집형 주류 정보·페어링의 적용 범위와 국가별 연령·노출 조건은 운영자가 검토해야 한다. 기존 소셜 로그인과 크레딧 지급, 닫힌 기본 가입 설정만으로 과거 회원과 향후 사용자 전체의 연령 경계를 입증할 수 없다. [지역](https://ai.google.dev/gemini-api/docs/available-regions) · [약관](https://ai.google.dev/gemini-api/terms) · [금지 사용 정책](https://policies.google.com/terms/generative-ai/use-policy) · [SakeZuki 가입 정책](../development/AUTH-NEXT-01_POLICY.md) |
| 모델·할당량 | 공식 모델 목록은 `gemini-3.5-flash-lite`를 제공하고 종료일을 공지하지 않았다. 실제 프로젝트 이용 가능 여부, 무료·유료 티어의 RPM·TPM·RPD 및 잔여량은 UNKNOWN. 할당량은 프로젝트 기준이며 일일 제한은 미국 태평양 시각 자정에 초기화된다. [모델](https://ai.google.dev/gemini-api/docs/models) · [종료 일정](https://ai.google.dev/gemini-api/docs/deprecations) · [사용량 제한](https://ai.google.dev/gemini-api/docs/rate-limits) |
| 가격 | 확인한 Standard 요금의 텍스트 입력은 100만 토큰당 $0.30, 출력은 추론을 포함해 $2.50. 컨텍스트 캐시 입력 $0.03, 명시적 캐시 저장 100만 토큰·시간당 $1.00. 적용 가능한 무료 한도는 $0이나 무료 데이터 처리 조건과 프로젝트 제한을 따른다. 아래 예산은 유료 Standard와 캐시 할인 0을 가정한다. [가격](https://ai.google.dev/gemini-api/docs/pricing) · [토큰](https://ai.google.dev/gemini-api/docs/tokens) |

## 외부 전송과 저장 경계

| 경로 | 외부 전송에 포함 | 주의할 경계 |
| --- | --- | --- |
| 레거시 음식→사케 MISS | 1차는 서버가 받은 음식 자유 입력을 trim해 전송한다. 2차는 같은 음식과 검색 조건·모델 생성 조건 설명, 후보 최대 40개의 `sakeNo`, 한·일 상품명, 종류, 주미, 정미보합, 일본주도, 산도, 도수, 지역을 보낸다. | 입력자가 자유 문구에 개인정보를 넣을 수 있다. 첫 모델 응답의 설명도 2차로 전달된다. 공용 `RECOMMEND_SAKE.food/reason`에 자유 텍스트가 남을 수 있다. |
| 신규 음식→사케 MISS | 1차는 `PairingFood`의 고정 음식·조리·양념 표시만 보낸다. 2차는 같은 표시, 최대 40개 `sakeNo`, 카탈로그 분류와 일본주도·산도·정미보합의 검증된 범위를 포함한다. 상품명·원천 지문·1차 자유 설명은 2차에 보내지 않는다. | 로그인·크레딧 예약과 별개로 1차와 2차의 프롬프트를 감사한다. 허용 어휘 밖 문구는 신규 요청의 전송 및 차감 전에 400으로 거부된다. 공용 V29 캐시는 정제 조건, 이유 코드와 검증 근거를 사용하며 회원별 취향은 순위 계산에만 사용한다. |
| 레거시 사케→음식 MISS | 상품 한·일명, 종류, 주미·효모, 정미보합, 일본주도, 산도, 도수, 양조장명과 지역. `sakeNo`는 내부 조회에 쓰고 프롬프트에는 넣지 않는다. | 승인 제보에서 비롯된 카탈로그 필드도 외부 전송을 위한 검토가 필요하다. 생성 음식명·이유가 `RECOMMEND_FOOD`에 남을 수 있다. 이번 품질 비교의 대상은 음식→사케다. |

사용자 ID·이메일·소셜 식별자·전화번호·취향·추천 이력·크레딧·제보 원문·관리자 정보는 구조화된 프롬프트 필드로 전달되지 않는다. 레거시 자유 입력이나 승인 카탈로그 필드 값 자체에 식별 정보가 섞일 수 있다. 새 테스트는 합성 이메일을 넣은 레거시 분석 요청과 신규 경계 400, 신규 평가의 직렬화된 고정 문구·카탈로그 수치, API 경로·헤더 존재·JSON Schema를 루프백에서 확인한다. 레거시 2차 및 사케→음식은 소스 감사 범위다. 기존 MySQL 검증은 신규 입력 거부 시 차감 및 Gemini 호출이 없고 과거 스냅샷 재열람이 유지되는 계약을 다룬다. [외부 요청 회귀 테스트](../../backend/src/test/java/com/sakezuki/backend/recommend/service/GeminiRequestBoundaryTests.java) · [크레딧 통합 검증](../../backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java)

현재 추천 코드의 진단 로그는 캐시 적중·개수·시간을 기록한다. Spring AI 프롬프트·완성문 observation, SDK HTTP 디버그, 프록시/APM 헤더·본문 수집과 예외 원문은 별도 노출 경계다. 평가에서는 Spring AI chat·chat client의 `observations.log-prompt`·`log-completion`, HTTP 헤더·본문 캡처와 본문을 포함한 예외·트레이스 저장을 끄고, 임의 실행 ID·분류된 오류 코드·지연·토큰 집계만 남긴다. API Key 값은 출력하지 않는다. 과거 회원 요청 원문·결과는 기존 보존·탈퇴 스크럽 경계를 따르며, 오래된 공용 캐시의 감사·표적 파기·복원 재적용은 별도 승인이 필요하다. 운영 원문과 캐시는 이 단계에서 조회하지 않았다. [레거시 캐시 감사 절차](../development/AUTH-NEXT-11_RELEASE_READINESS.md) · [탈퇴 정리 계약](../development/AUTH-NEXT-10_WITHDRAWAL_CLEANUP.md)

## 격리 평가 구성과 01B 실행 순서

1. 평가 전용 MySQL 8.4/V29와 임시 애플리케이션을 운영과 분리한다. 코드 SHA, JDK·의존성, 모델·프롬프트·온도·thinking, 샘플·카탈로그 SHA-256, DB 스키마·시각 및 평가 ID 매핑을 매니페스트에 고정한다. 승인된 카탈로그 fixture는 공개 가능한 상품 번호·이름·추천 프로필의 필요한 필드만 가져오거나 합성한다. 회원·제보·관리자·운영 캐시·운영 백업·객체 저장소 경로를 포함하지 않는다. 후보별 수치와 상품명도 레거시 전송 전에 검토한다. 합성 계정과 유효한 합성 크레딧 지급분을 전용 DB에서 준비한다.
2. 네트워크는 기본 차단하고 mock에서 두 경로, 요청별·전체 중단 제어, 타임아웃·타입 오류·429·503·응답 유실, 재시도 누수 0, 환급·멱등성과 사용량 미수신을 확인한다. 운영 비밀을 가져오지 않는다. 승인된 제한이 모의 검증을 통과하고 실제 호출 승인이 기록되면 전용 프로젝트의 지정 호스트·모델·엔드포인트만 연다.
3. [기존 워크시트](AUTH-NEXT-11_GEMINI_EVALUATION.md)의 16개 문구를 그대로 입력한다. 직접 오프라인 확인에서 11개가 지원됐고 KR01·WEST01·EDGE01·EDGE02·EDGE03의 5개가 `INPUT_UNSUPPORTED`였다. 원래 문구와 상태를 유지하고 실패율·품질의 분모에서 입력 거부를 별도 집계한다. 표준군에서는 같은 합성 입력을 레거시 기준선으로 평가할 수 있다.
4. 동일한 고정 카탈로그로 레거시 OFF와 신규 경로를 각각 실행한다. 레거시 캐시와 신규 평가 namespace의 cold 상태를 사전 확인한다. 새 공용 평가 1건을 저장한 뒤 별개 합성 요청 키와 예약 시점 취향으로 OFF·SWEET·DRY 및 maxRise 1·2를 비교한다. 순위 계약을 바꿀 때 평가 namespace를 고정해 HIT를 확인한다. 근거 부족은 해당 평가의 후보 근거를 그대로 사용하는 순위 fixture로 비교한다. warm/HIT는 기존 평가를 재사용하고 사용자당 추가 AI가 발생하면 즉시 중단한다. 실제 HTTP 계측은 합성 계정으로 인증·차감·스냅샷까지 포함한다.
5. 평가자 둘이 워크시트로 블라인드 채점한다. 식품 적합도·설명 자연스러움·사실 오류·다양성·취향 반영을 모드별 비교한다. 카탈로그는 실행 중 쓰기를 차단한다. 사실 환각·적합도 등급 역전·부당 차감·개인화 추가 요청·개인정보 노출은 각각 0건을 요구한다. 식품 적합성 허용 차이, 반복 결과의 일관성 및 p95 가드 수치는 실행 승인에 포함한다. 억지 표현 교체, 검증 중 알고리즘 변경, 재호출로 성공만 골라 세는 방식을 사용하지 않는다.
6. 첫 파일럿의 요청 행 수·사용량·비용 추정과 공급자 콘솔의 집계를 대조한다. 기준을 통과한 경우에만 표준 또는 반복군으로 확대 승인한다. 실행 종료 시 외부 송신을 닫고 합성 평가 결과와 비식별 계측을 승인된 보존기간 안에서 재사용한다.

## 계측과 비용 계산

| 항목 | 현재 | 01B 최소 계측 |
| --- | --- | --- |
| 실제 요청 수, Gemini 응답시간, 실패·재시도 | 논리 호출 지점만 확인 가능. Spring AI/SDK/스키마 반복을 포함한 실제 전송 계수는 없음. | 평가 전용 전송 경계에서 네트워크 시도 전 원자적 카운터·예산 예약. 성공·HTTP 상태군·타임아웃·구조 오류 및 최초 전송부터 응답 종료까지 monotonic ms. 논리 요청/전송 시도 분리. |
| 입력·출력·추론·캐시 사용량 | SDK는 `usageMetadata`를 파싱하고 Spring AI는 Usage로 연결한다. 서비스의 `entity()` 경로에서 보존하지 않는다. Spring AI의 일반 입력·출력·전체 지표로는 세부 항목과 이전 실패 시도를 모두 복원할 수 없다. | 공급자 응답에서 공식 숫자 필드와 유효 모델/서비스 티어만 추출한다. 응답 유실은 UNKNOWN으로 두고 요청별 최대치를 차감한 상태로 유지한다. |
| DB 후보 검색·캐시·순위·엔진 | 신규 서비스는 캐시 적중, `rankNanos`, `totalNanos` debug 항목을 남긴다. 단계별 영속 집계는 없다. | 기존 서비스/매퍼의 캐시 조회·후보 SQL·근거 일괄 조회·순위·엔진 종료에 최소 타이머. HTTP 호출자 타이머와 별도 집계한다. |
| 전체 HTTP와 오류율 | 이 평가의 실제 측정은 없음. | 요청별 결과와 소요, 지원/거부/공급자·앱 실패를 구분한다. OFF·SWEET·DRY, HIT/MISS, 성공·실패에 따라 표본 수 `n`, p50/p95, 실패 수와 분모를 보고한다. 소규모 파일럿 p95는 표본 관측치다. |

공식 `promptTokenCount`(P)는 캐시 토큰 C를 포함한다. `candidatesTokenCount`(O)는 응답 후보 출력, `thoughtsTokenCount`(T)는 추론, `cachedContentTokenCount`가 C다. 평가 경로는 도구·명시적 공급자 캐시를 사용하지 않는다. 요청별 추정식은 `((P-C)×0.30 + C×0.03 + (O+T)×2.50)/1,000,000` USD. `totalTokenCount`는 대조용이며 별도 과금 합산에 넣지 않는다. 묵시적 캐시 할인이 발생하면 받은 C로 사후 반영한다. 사용량이 누락됐거나 모델 또는 티어가 다르면 별도 표시하고 보수적 한도를 유지한다. [UsageMetadata](https://ai.google.dev/api/generate-content#UsageMetadata) · [요금표](https://ai.google.dev/gemini-api/docs/pricing)

### 승인 제안값

정상 MISS는 음식당 각 경로 2회, warm/HIT·개인화는 0회다. 예상치는 전송당 입력 4,000 + 출력 400 + 추론 200 토큰으로 가정했다. 상한 제안은 전송당 입력 12,000과 출력·추론 합계 2,048 토큰, 최초 시도만 허용한다. A 표본은 B에 재사용하고 C는 B에 추가한다. USD, 세금·환율 제외.

| 규모 | 구성 | 예상 / 최대 전송 | 예상 입력 / 출력 / 추론 | 최대 입력 / 출력+추론 | 예상 / 보수적 최대 / 로컬 중단선 |
| --- | --- | ---: | ---: | ---: | ---: |
| A 최소 파일럿 | JP04·JP05·KR03·WEST02 두 경로, 신규 거부 5건은 오프라인 | 16 / 16 | 64,000 / 6,400 / 3,200 | 192,000 / 32,768 | $0.0432 / $0.13952 / $0.15 |
| B 표준 누적 | 레거시 16개, 신규 지원 11개, 개인화는 같은 평가 재사용 | 54 / 54 | 216,000 / 21,600 / 10,800 | 648,000 / 110,592 | $0.1458 / $0.47088 / $0.50 |
| C 반복 누적 | B에 지원 음식 6개 cold 쌍 1회 추가, warm 별도 | 78 / 78 | 312,000 / 31,200 / 15,600 | 936,000 / 159,744 | $0.2106 / $0.68016 / $0.75 |

C의 추가분은 24회, $0.0648 예상 및 $0.20928 상한이다. 공급자 재시도와 스키마 재호출의 허용 상한은 각각 **0**으로 제안한다. 실패가 발생하면 자동 재시도하지 않고 승인 범위에서 중단 여부를 판단한다. endpoint 호출과 별도로 상한을 검증한다.

- 전송하기 직전에 모델·요청 유형·시도 수·입력량·남은 예산을 점검한다. SDK `attempts=1`, Spring 재시도 0 및 스키마 재호출 금지를 실제 모의 전송으로 검증한다. 전송·DNS·연결 실패와 응답 유실 여부도 구분한다. 앱 일일 생성 보호보다 좁은 평가 상한을 유지한다.
- 직렬화된 음식·후보·JSON Schema까지 포함한 입력에는 승인된 보수적 산정 상한을 적용한다. 로컬 문자 수만으로 공급자 토큰 수를 확정하기 어려우면 상한을 입증할 수 있을 때까지 차단한다. 향후 별도 승인된 `countTokens`를 쓰는 경우 해당 트래픽도 독립적으로 승인하고 계수한다.
- 서버의 `spring.ai.google.genai.chat.max-output-tokens` 및 모델이 지원하는 `thinking-level` 또는 `thinking-budget`을 검토해 요청에 적용하고 **둘의 합산 과금량**을 제어할 수 있는지 확인한다. 2,048 합계가 보장되지 않으면 예산과 정책을 다시 승인한다. 요청별 명시적 타임아웃(파일럿 시작 제안 20초)을 두고, 일관된 설정으로 두 경로를 비교한다.
- 공급자 사용량 한도·청구 예산 알림과 로컬 강제 차단을 구분한다. 공급자의 최종 청구에는 적용 티어, 세금, 캐시와 응답 유실 등으로 차이가 생길 수 있다. 결제 프로젝트 한도가 UNKNOWN인 동안 무료 할당량을 전제하지 않는다.

## 승인 체크리스트와 독립 QA 인수인계

**운영자·사용자 확인 항목**

- [ ] 평가 전용 프로젝트, 실제 Developer API 티어/결제 상태 및 모델 접근·제한·종료일, 키의 API/호출 경계, 평가 송신 지역을 비밀 없이 확인한다. 키·결제 변경은 별도 승인으로 처리한다.
- [ ] 카탈로그 fixture와 합성 음식만 전송하는 범위, 유료·무료 데이터 처리 조건과 보존/국외 이전, 평가자와 결과 보존·열람 경계를 승인한다. 지역·연령 제한, 주류 서비스에 관한 판단은 공개 출시 승인에 별도로 기록한다.
- [ ] A/B/C 중 실제 실행 범위, 모델·온도·토큰 상한, 전송 상한·재시도 0·타임아웃, USD 중단선 및 품질 가드를 승인한다. 첫 실행은 A를 제안한다.

**01B 구현 및 독립 QA 항목**

- [ ] 격리 환경과 카탈로그 매니페스트, 운영 저장소와의 네트워크 차단, 허용된 데이터 전송 경계를 검증한다.
- [ ] SDK/프록시에서 실제 전송 상한, 응답 유실·UNKNOWN 사용량, 스키마 오류와 429·503에서 재시도 0, 로그·예외 비노출을 모의 공급자로 검증한다.
- [ ] 워크시트 16개 원문과 신규 5건 입력 거부, 신규 평가 재사용 및 요청당 1크레딧·환급·멱등성을 기존 증적과 대조한다. 테스트 도구에 실제 키가 필요 없는지, 외부 호출 기본값이 닫혀 있는지 독립 확인한다.
- [ ] 승인과 모의 검증이 갖춰진 시점부터만 A를 실행한다. 실패 사유와 미확정 사용량을 포함해 리뷰하고 후속 B/C는 별도 진행 조건을 확인한다.

이번 준비에서 제품 코드·의존성·스키마는 변경되지 않았다. 추가 파일은 이 문서와 루프백 `GeminiRequestBoundaryTests`이며, [개발 인수인계](../development/HANDOFF.md)에서 연결한다. 직접 검증은 Gradle 의존성 해석, 워크시트 16건 파서 오프라인 실행, Java SDK 루프백 직렬화 표적 테스트, 문서 링크 및 diff 검사다. 과거 모의 HIT p50 16.2ms/p95 59.0ms·유료 MISS 216ms는 AUTH-NEXT-11이 재사용한 모의 결과다. 이번 준비에서 실제 토큰·응답시간·품질 표본은 수집하지 않았다.

기존 P3 `getCandidateFacts()`와 `getCandidateDisplays()` 간 카탈로그 스냅샷 불일치는 확인된 기술 부채로 유지한다. 어휘·한국어 조사·방어회·복합 소스는 RECOMMEND-QUALITY-02A, 추천 이유 템플릿 반복은 후속 품질 개선 대상이다. 추가 기술 부채는 음식 분석의 프롬프트와 JSON Schema 간 `null` 계약이다. 프롬프트는 불확실한 값에 `null`을 허용하지만 설치된 스키마 검증은 숫자 타입을 요구했다. 같은 모의 `null`을 계속 반환했을 때 경고 4건과 HTTP 4회가 발생했고, 서비스는 마지막 응답을 역직렬화했다. 공급자의 실제 빈도는 미측정이다. 품질 기준선을 유지하고 01B에서 모의 재호출 차단과 이 경우의 실패 분류를 확인한다. 레거시 자유 텍스트 전송, 요청별 예산 차단·usage 수집 공백 및 서버의 연령 경계도 실제 평가 또는 공개 실행 게이트에 남겼다. [기존 P3 및 운영 경계](../development/AUTH-NEXT-11_RELEASE_READINESS.md)
