# RECOMMEND-QUALITY-01B 격리 모의 추천 평가

기준 main은 `6d75184955c9299455d81fdad85fdfe9c67df3fb`다. [PR #63](https://github.com/ki-sd/SakeZuki/pull/63), [PR #64](https://github.com/ki-sd/SakeZuki/pull/64), [PR #65](https://github.com/ki-sd/SakeZuki/pull/65)는 병합됐다. #65 검증 HEAD `0f93b1c1bca6e78c6ec3f085e3f67b679da8f4ab`의 [PR CI](https://github.com/ki-sd/SakeZuki/actions/runs/49112622819)는 통과했다. [병합 후 main CI](https://github.com/ki-sd/SakeZuki/actions/runs/49116103963)는 Tools 의존성 해석 중 Maven Central HTTP 429로 중단됐다.

## 실행 모드

공유 Java 21/Gradle 환경을 활성화한 뒤 저장소 루트에서 실행한다. 기본 DRY_RUN은 기존 워크시트의 16개 합성 입력과 카탈로그를 읽어 SHA·모델·예산을 매니페스트로 출력한다. Docker와 공급자 연결을 시작하지 않는다.

```bash
source /workspace/sakezuki-dev/activate.sh
PYTHONDONTWRITEBYTECODE=1 python3 scripts/recommend_quality.py
PYTHONDONTWRITEBYTECODE=1 python3 scripts/recommend_quality.py MOCK --offline
```

MOCK은 기존 Compose MySQL 8.4 이미지를 임의 프로젝트 이름과 tmpfs DB로 기동한다. 공급자 URL을 고르거나 실제 키를 읽는 인수는 없다. Java는 일회용 자격증명과 전용 DB 표식을 Flyway 시작 전에 확인한다. V29 적용 후 일회용 DB의 후보 프로필과 레거시 추천 캐시를 비우고 합성 양조장·평가용 사케 7개 및 합성 회원을 설정한다. 평가 중 카탈로그 쓰기는 없다. 앱과 공급자 및 HTTP 사용자 요청은 127.0.0.1을 사용한다. 실행기는 테스트 소스에 있으며 운영 JAR·라우트·플래그 기본값·추천 동작은 유지된다. LIVE는 실행기 진입점에서 거부한다. [기존 Cloud 정책](../development/CLOUD_SETUP.md) · [실행기](../../scripts/recommend_quality.py) · [합성 카탈로그](../../backend/src/test/resources/recommend-quality/catalog.csv)

## 전송과 비용 경계

- 테스트 전용 공급자는 기존 GeminiRecommendServiceImpl과 Spring AI·Google Java SDK 1.65.0을 사용한다. SDK에는 고정된 루프백 포트와 가짜 키를 주입한다. 연결 전 OkHttp 인터셉터에서 URL·POST·v1beta generateContent 경로·모델·직렬화 본문 크기·출력 설정·실행 상태를 검사하고 전송권과 비용을 원자적으로 예약한다. 네트워크 인터셉터가 동일 요청의 두 번째 교환을 거부한다. 리다이렉트·프록시·연결 자동 재시도를 설정에서 끈다.
- SDK 최대 시도 1회, Spring AI 추가 시도 0회, 구조화 응답 추가 **HTTP 전송** 0회다. 기존 Schema advisor 자체는 그대로 실행되며 재요청 시도는 가드에서 차단된다. 공급자 요청 전체 timeout은 20초다. 모의 타임아웃 검증은 900ms에서 늦은 응답을 보내도 앱에 결과 스냅샷이 생기지 않고 크레딧을 복구함을 확인한다.
- 모의 실행당 최대 16회, 호출당 12,000 + 2,048 토큰 가정 및 출력·추론 합계 목표를 사용한다. 1회 예약 $0.00872, 16회 합계 $0.13952, 비용 차단선 $0.15이다. 정수 nano-USD로 계산한다. 정상 사용량은 입력에서 캐시 부분을 분리하고 출력과 추론에 각각 출력 요율을 적용한다. 전체 토큰은 대조용이다. 타임아웃·응답 유실·사용량 누락에는 UNKNOWN으로 예약액을 유지한다. 연결 실패는 별도 기록한다. 실제 공급자 청구는 별도 지표다.
- 같은 작업공간의 실행 ID는 `/workspace/.sakezuki-quality-runs`에 원자적으로 등록한다. 중단·실패 뒤에도 그 경로에서 같은 ID는 재사용할 수 없다. 실행별 기록 디렉터리는 소유자만 접근하며 등록 파일을 수동 삭제하거나 다른 머신에서 실행하는 범위까지는 추적하지 않는다.
- MOCK 입력 바이트 상한은 실제 Google 토큰의 입증 근거로 쓰지 않는다. 2,048은 모의 사용량의 검증 한도이며 Google 운영 모델의 과금 상한은 미확인이다. 현재 Cloud egress 정책에 Gemini API 호스트가 없으며, JVM 전체의 네트워크 수준 무송신은 독립 검증하지 않았다. 실제 endpoint·토큰·비용 및 LIVE 준비 판정은 차단 상태다. [공급자 조건·요금 산정](RECOMMEND-QUALITY-01A_PREPARATION.md#계측과-비용-계산) · [전송 가드](../../backend/src/test/java/com/sakezuki/backend/recommend/service/EvaluationTransport.java)

## 표본과 산출물

파일럿 A의 네 음식 JP04·JP05·KR03·WEST02는 레거시/신규 OFF 각각 두 번의 공급자 전송으로 시작한다. 신규 평가 결과를 SWEET·DRY maxRise 1/2와 warm에서 재사용한다. 5개 미지원 입력은 HTTP 400, 차감·송신 0, INPUT_UNSUPPORTED로 기록한다. 근거 부족 조건은 같은 합성 카탈로그 근거로 기존 순위 함수를 직접 확인하며 HTTP 표본에서 제외한다. 동일 요청 키 재열람은 추가 차감·전송 없이 기존 결과를 반환해야 한다. [16개 입력과 블라인드 채점표](AUTH-NEXT-11_GEMINI_EVALUATION.md)

| 산출물 | 내용 |
| --- | --- |
| manifest.json | 실행 ID·승인 모드·SHA·스키마·의존성, 모델·프롬프트·평가 namespace·온도·출력·thinking 및 상한, 음식·카탈로그 해시 |
| provider-mock.json | 모의 전송 수·지연·HTTP/응답 상태, 유효 모델/티어, 사용량 숫자, 예약액·추정치 |
| metrics.json | HTTP 및 SQL 후보 검색·캐시·근거, 순위·엔진·크레딧 단계 시간, HIT/MISS, 그룹별 n·p50·p95·성공·실패·분모 |
| blind.json / private-mapping.json | 모드를 가린 평가 ID·음식·TOP 3·이유·합성 근거 및 채점 항목, 별도의 비공개 모드 매핑 |
| diagnostic-reference.json | 별도 타임아웃 모의 실행과 응답 유실·크레딧 복구 증적 연결 |

통합 모의 실행에서 정상 파일럿 공급자 16회, 개인화 및 warm 추가 호출 0회, 지원하지 않는 입력 5건에서 추가 호출·차감 0을 확인했다. 타임아웃 진단은 별도 1회다. 모의 공급자의 16회 사용량 기준 비용은 $0.010544다. 개발 중 첫 성공 표본의 HTTP p50/p95는 레거시 MISS 155.71/1,145.35ms(n=4), 신규 OFF MISS 144.20/229.83ms(n=4), warm HIT 61.97/73.17ms(n=4)였다. 실제 운영 SLA나 Gemini 품질·가격 측정이 아니다.

전송 표적 테스트는 429·503·리다이렉트·타임아웃·응답 유실을 포함하고 실제 루프백 수신 수를 비교한다. 잘못된 JSON·모델 차이·사용량 누락·토큰 초과·후보 3건 미만도 포함한다. 분석 숫자 필드의 null은 기존 Schema 불일치를 재현하며 실제 재전송 없이 차단한다. 출력과 로그에는 프롬프트·응답 전문, 키·헤더 또는 사용자 데이터를 포함하지 않는다. 블라인드 결과는 필요한 합성 추천 정보만 별도로 보관한다.

## 독립 QA와 01C 승인

1. 같은 HEAD에서 표적 테스트와 DRY_RUN, LIVE 거부를 실행한다. 새 실행 ID로 MOCK을 실행한 뒤 동일 ID를 다시 실행해 거부와 기존 기록 보존을 확인한다. 모의 수신 수·지연·예산·예약 복구·HIT 증적을 산출물에서 비교한다.
2. 운영자와 사용자는 평가 전용 API 프로젝트·티어·모델·지역·데이터 처리 조건, 공개 가능한 fixture와 외부 전송을 승인한다. 공급자 공식 토큰 경계와 허용 egress를 확인하고 실제 호출 및 비용 한도를 별도로 승인한다.
3. 어휘·조사·어종·복합 조리는 02A, 설명은 02B, 근거/표시 조회 시점은 02C에서 다룬다. 운영 타임아웃·재시도·사용량·비용 통제, null 계약 통일과 레거시 입력 전송은 03으로 남긴다. 신규 P0~P3 제품 동작 결함은 이번 모의 검증에서 확인되지 않았다. 운영 마이그레이션·신규 추천 활성화·공개 가입은 차단 상태다.
