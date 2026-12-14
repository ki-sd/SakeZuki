# RECOMMEND-QUALITY-01C Gemini 평가 실행 준비

검토일은 **2026-12-14 KST**, 시작 기준 main은 `fedf4f02d45c1ba0e7e326cbe906b5fa2093b1f8`이다. [PR #66](https://github.com/ki-sd/SakeZuki/pull/66)의 검증 HEAD `539d2c823881f9614fcc4e2e862be5d515151f58`는 [PR CI](https://github.com/ki-sd/SakeZuki/actions/runs/49237027660)와 사용자 제공 독립 QA를 통과했다. [병합 후 main CI](https://github.com/ki-sd/SakeZuki/actions/runs/49241609610)는 별도 실행이다. 이번 작업의 Gemini generateContent·countTokens·인증 모델 조회는 **0회**다. 제품 추천 코드와 운영 JAR에는 평가 경로를 추가하지 않았다. [01A 정책](RECOMMEND-QUALITY-01A_PREPARATION.md) · [01B 모의 실행](RECOMMEND-QUALITY-01B_MOCK_EVALUATION.md)

## 카탈로그와 데이터 범위

Flyway V2 시드의 SAKE, BREWERY, SAKE_RECOMMEND_PROFILE에서 허용 필드만 읽어 결정적으로 선별한 72개 상품이다. 같은 4가지 주종과 최소 40개 후보 풀을 동시에 확보하고, 양조장 편향을 줄이기 위해 한 양조장당 최대 2개로 제한했다. 실제 공급자가 반환할 음식별 TOP 40 분포나 모집단 대표성을 주장하지 않는다. 상품명과 수치는 시드의 값이며, 없는 수치는 NULL을 유지한다. 단맛·드라이 분류는 기존 추천기의 일본주도·산도 조건을 이용한 수치 신호다. 시음 판정은 아니다.

| 항목 | 분포 |
| --- | --- |
| 상품·양조장·지역 | 72개 · 68곳 · 34개 지역 |
| 특정명칭 | 준마이·준마이긴죠·준마이다이긴죠·혼죠조 각각 18개 |
| 취향 신호 | 단맛 4 · 드라이 12 · 근거 일부 누락 16 · 기타 40 |
| 누락 | 일본주도 15 · 산도 16 · 정미보합 15 · 한글 상품명 12 · 도수/지역 0 |

원본 SHA-256 `9c6306b444835491e96c00144f65fa31505001b8a858a54cdbb0631d2700a7f4`, 선별 JSON SHA-256 `7426a7a047c1d1608ed349ea63428bcfa19259a27eb61c42fa06acbce02fcbd9`. 내부 상품·양조장 번호, 상품 한·일명, 종류, 주미 한·일명, 일본주도·산도·정미보합·도수, 지역과 추천용 범위만 보관한다. 원천 ID, 이미지 URL, 연락처, 회원·관리자·제보와 캐시는 뺀다. 기존 시드는 제3자 사이트와 연결된다. 앞서 기록한 이미지의 개인 이용 허가는 상품 자료의 AI 외부 전송 허가를 포함한다고 볼 근거가 없다. 선별 fixture는 **검토용**이며 외부 전송은 권리 범위를 확인할 때까지 차단한다. 구체적인 자료 출처가 다른 상품으로 교체할 경우 값을 추정해 채우지 않고 새로운 해시로 다시 승인한다. [시드 출처 조사](../development/IMG-01_IMAGE_SOURCES.md) · [기존 이미지 이용 범위](../development/IMG-03C_IT_REAL_CATALOG_PILOT.md) · [공식 문의](https://sake-guide.com/ja/contact) · [추출기](../../scripts/recommend_quality_catalog.py)

## 로컬 실행 및 승인 경계

```bash
source /workspace/sakezuki-dev/activate.sh
PYTHONDONTWRITEBYTECODE=1 python3 scripts/recommend_quality.py DRY_RUN --seed-catalog
PYTHONDONTWRITEBYTECODE=1 python3 scripts/recommend_quality.py MOCK --seed-catalog --offline
PYTHONDONTWRITEBYTECODE=1 python3 scripts/recommend_quality.py LIVE --run-id <UUID> --approval <private-json>
```

첫 명령은 해시와 승인에 바인딩할 값들을 출력한다. 둘째 명령은 같은 자료의 40개 후보, 기존 추천 HTTP, 일회용 MySQL 8.4/V29, 합성 회원·크레딧과 공용 캐시를 루프백 공급자로 검증한다. 기본 MOCK은 01B 합성 CSV를 사용한다. Seed MOCK의 최대 JSON 전송 바이트는 64KiB이며 Google 토큰과 별개다. 운영 DB, 운영 자격증명, 제3자 사이트를 이 명령들에서 연결하지 않는다. 원본 상품의 수치와 이름을 포함한 검토 파일이 필요하면 `python3 scripts/recommend_quality_catalog.py`의 stdout을 비공개 파일로 저장한다.

셋째 명령은 이 버전에서는 네트워크 연결 전 승인을 검사한 뒤 중단한다. 평가 ID, 커밋 SHA, 카탈로그·음식 해시, 모델·옵션·서비스 티어, HTTPS endpoint, 단가·상한, 사용자 승인·프로젝트·권리·데이터 처리·독립 QA의 참조가 일치해야 한다. 문서 기본 골격은 같은 `--run-id`를 준 DRY_RUN의 `liveApprovalBindings`다. 이를 승인으로 사용하려면 사용자가 별도 기록을 관리해야 한다. 참조 문자열의 형식 검사만으로 승인자의 신원을 인증하지 않으며, 후속 활성화 시 파일의 작성·보관 권한을 운영자가 통제해야 한다. 동작하는 LIVE 승인 파일이나 키를 배포하지 않는다.

테스트 소스의 HTTPS SDK 어댑터는 `POST https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent`만 허용한다. 호스트·포트 443·경로·method를 연결 전과 네트워크 교환 전에 검사하며 URL query, 사용자 정보, 리다이렉트, 프록시, 연결 재시도와 SDK/Spring 추가 호출을 차단한다. 기본 TLS 검증을 사용한다. 정확히 검증된 JSON 바이트의 SHA-256과 요청별 토큰 증거를 요구하고, 검사한 바이트를 전송용 본문에 고정한다. 모델·티어가 누락되거나 어긋나면 해당 응답을 채택하지 않고 실행을 중단하며 그 전송의 예약은 유지한다. LIVE 어댑터에 신뢰된 토큰 증거를 주입하고 실제 실행에 연결하는 작업은 아직 차단돼 있다. 실제 키는 승인된 평가 호스트의 비밀 관리나 평가 전용 환경변수로만 주입한다. 채팅, CLI 인자, 매니페스트, 로그에는 넣지 않는다. [전송 구현](../../backend/src/test/java/com/sakezuki/backend/recommend/service/EvaluationTransport.java) · [Developer API](https://ai.google.dev/api/generate-content)

Cloud의 유효 목적지 목록에 Gemini 호스트가 없고, 평가 JVM 전체 egress allowlist는 미입증이다. 우회 없이 승인을 별도로 받은 평가 환경이 필요하다. 추천 환경은 사용자 통제 Linux/VM에서 전용 DB와 직접 TLS, 제한된 egress, 보호된 실행 ID 저장소를 구성하는 방식이다. Windows는 Java 21·Docker/WSL2를 사용할 수 있으나 이번 검증은 Cloud Linux에서 수행했고 실행 ID 저장소의 POSIX 권한을 그대로 지원하는 WSL2/Linux 경로가 필요하다. 운영 OCI를 평가 기본값으로 쓰지 않는다.

## 토큰과 비용

12월 14일 공식 문서 재확인 기준 Gemini 3.5 Flash-Lite Developer API Standard는 100만 토큰당 텍스트 입력 $0.30, 캐시 입력 $0.03, 출력·추론 $2.50이다. 소비자 Gemini 구독은 API 프로젝트의 Billing 또는 API 티어가 아니다. 실제 프로젝트, Billing, 모델 접근, 송신 지역과 한도는 사용자 확인 대기다. 소비자 데이터와 운영 키는 평가 대상으로 삼지 않는다. 유료 처리 조건 및 악용 방지 보존 조항을 함께 확인한다. [모델과 Standard 요금](https://ai.google.dev/gemini-api/docs/models/gemini-3.5-flash-lite) · [약관](https://ai.google.dev/gemini-api/terms) · [악용 모니터링](https://ai.google.dev/gemini-api/docs/usage-policies)

- **입력 UNVERIFIED.** SDK의 바이트 수와 실제 토큰 수는 다르다. 공급자가 제공하는 오프라인 동일 tokenizer를 확인하지 못했다. 공식 v1beta countTokens는 `generateContentRequest` 전체를 전달할 수 있다. 음식·후보·시스템 지시·JSON Schema를 넣은 직렬화 본문에 대한 수치와 생성의 promptTokenCount를 대조하고, 스키마/서버 오버헤드 처리 의미를 확인한다. 정확한 객체·버전·바이트 해시에서만 결과를 재사용한다. countTokens 자체도 같은 자료를 전송한다. 현재 허용 횟수는 0회이며, 불확실성이 해소되면 최대 **16회 별도 승인**, 재시도 0회로 제안한다. 단가표에서 countTokens의 별도 청구·프로젝트 한도 적용은 입증하지 못했다. 실제 적용을 확인하기 전 비용 0으로 잡지 않는다. [countTokens 요청 스키마](https://aistudio.google.com/api-reference/tokens/count-tokens)
- **출력·추론 UNVERIFIED.** 모델의 기본 thinking은 MINIMAL이고 제안 요청도 MINIMAL, 후보 수 1, maxOutputTokens 2,048을 지정한다. MINIMAL은 추론량 0을 약속하는 값이 아니다. 공식 GenerateContent REST는 maxOutputTokens를 후보 토큰 상한이라고 설명한다. Interactions API의 생각 포함 상한 정의를 이 REST 계약에 그대로 적용할 수 없다. 공급자가 합계를 보장하는 근거를 확보하거나 별도 추론 상한·보수적 예약 확대·파일럿 축소 중 하나를 사용자와 정한다. 실제 유효 옵션과 모델은 승인 직전에 고정한다. [GenerateContent 옵션](https://ai.google.dev/api/generate-content) · [Thinking 모델](https://ai.google.dev/gemini-api/docs/thinking)
- 생성은 네 음식 × 두 경로 × 분석·최종 평가로 **최대 16회**, 개인화 추가 생성 0회, timeout 20초, 재시도 0회다. 01A의 기대 사용량 가정에서 **$0.0432**, 입력 12,000·출력과 추론 합계 2,048을 전제로 **$0.00872/회**, **$0.13952/16회**, 로컬 중단선 **$0.15**다. Google 청구 보장은 아니다. nano-USD 예약과 정산, 사용량 UNKNOWN 시 예약 유지, 모델·티어 불일치 차단을 기존 transport에 연결했다. Cloud Billing 알림은 별도 운영 지표다.

## 결과와 독립 QA

파일럿 JP04·JP05·KR03·WEST02 및 LEGACY/OFF/SWEET 1·2/DRY 1·2/WARM을 유지한다. 실제 상품 Seed MOCK은 개인화로 순위가 바뀌지 않아도 정상이다. 공급자 실패·입력 미지원은 품질 목록에서 제외되며 결과를 재생성하거나 채우지 않는다. 실제 시음이나 공급자 품질 비교는 이 단계에서 수행하지 않았다.

블라인드 검사는 `blind.json`의 최상위 키 수가 아닌 `rows`를 센다. 정상 MOCK의 28개 결과와 33개 내부 매핑을 요청 상태 및 고유 ID로 대조하고, 실패·미지원 5건은 매핑에만 남긴다. WARM 4개는 성능 표본이다. 평가자에게는 나머지 24개만 담긴 `quality-blind.json`과 [채점표](AUTH-NEXT-11_GEMINI_EVALUATION.md)를 제공한다. 모드·알고리즘·비공개 매핑을 분리하고 허용 필드와 연락처/키 패턴을 검사한다. 자동 패턴 검사는 실제 산출물의 배포 전 검토를 대체하지 않는다. 모의 개인화·캐시·전송·토큰·크레딧 시간은 n·p50·p95와 함께 기록한다. 01B의 $0.010544는 합성 사용량이고 운영 SLA 표본이 아니다.

01B 당시 Codex의 15건은 한 번의 Gradle 호출에서 `EvaluationTransportTests` 14건과 01A `GeminiRequestBoundaryTests` 1건을 합친 값이다. 독립 QA의 14건은 01B transport 클래스 범위이며 MySQL 1건은 별도다. 01C 신규 HTTPS 정책 테스트는 별도의 2건이다. 확인 명령은 다음과 같다.

```bash
PYTHONDONTWRITEBYTECODE=1 python3 scripts/test_recommend_quality.py
(cd backend && bash gradlew --offline test --tests '*EvaluationTransportTests' --tests '*GeminiRequestBoundaryTests' --tests '*LiveEvaluationPolicyTests')
```

Antigravity는 동일 HEAD에서 미승인 LIVE, 바뀐 해시·모델·endpoint, 실제 토큰 증거가 없는 SDK 호출의 연결 전 거부를 확인한다. 동일 ID 재사용, 16회 및 모의 오류 재시도 0회, Seed MOCK의 40개 후보, 28/33 및 WARM 제외 24개를 대조한다. 런타임 전체 egress, 실제 입력·출력 한도, 과금과 품질은 미입증 상태를 유지한다. 작업별 모의 산출물은 `/workspace/.sakezuki-quality-runs/<UUID>/`에 남고, 권한이 있는 평가자에게 `quality-blind.json`만 전달한다.

실제 실행 승인을 받기 전에 사용자는 별도 Developer API 프로젝트의 Billing 연결 여부·요금제·모델 권한·RPM/TPM/RPD·API Key 제한·지역을 콘솔에서 확인한다. 외부 전송할 72개 표본의 출처·범위·보존/처리를 검토하고, 승인된 호스트와 토큰 검증 방식을 정한다. 독립 QA 후 생성 16회와 countTokens 0회 또는 별도 최대 16회, 단가·비용 중단선을 승인하고 이후에만 키를 해당 호스트에 설정한다. 01C PR에는 실제 실행을 활성화하는 상태가 없다.
