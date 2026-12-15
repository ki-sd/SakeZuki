# RECOMMEND-QUALITY-02C 추천 근거와 표시 일관성

기준 main은 `48e051b159b1c72b11cebffcc4243d8a5af21ac8`이다. [PR #68](https://github.com/ki-sd/SakeZuki/pull/68)의 검증 HEAD는 `1bd68db58f558052fd3db1a057338fd2d2b1b036`이며, [PR CI](https://github.com/ki-sd/SakeZuki/actions/runs/49349565162)와 [병합 후 main CI](https://github.com/ki-sd/SakeZuki/actions/runs/49355856825)가 통과했다. PR #68 독립 QA는 사용자 제공 PASS다. [AUTH-NEXT-11의 P3 기록](../development/AUTH-NEXT-11_RELEASE_READINESS.md) · [정규화 기준선](RECOMMEND-QUALITY-02A_FOOD_NORMALIZATION.md)

## 결함과 변경

캐시 HIT는 `usable()`에서 상품 근거를 읽고 fingerprint를 검사한 뒤 순위를 계산했다. 응답 조립 시 `getCandidateDisplays()`가 이름·표시 산도·이미지를 다시 읽었다. MISS도 Gemini 평가 뒤 같은 `usable()`를 거쳐 캐시를 발행했고, 이후 최종 표시를 다시 읽었다. 두 SELECT 사이에 커밋된 변경 때문에 이유에는 이전 산도, 표시에는 새 산도가 들어갈 수 있었다.

최종 평가를 검증하는 SELECT에 기존 근거 및 fingerprint 입력과 기존 표시 컬럼을 합친다. MySQL InnoDB의 한 non-locking SELECT에서 같은 읽기 시점의 값들이 나온다. 결과를 상품 ID로 연결하고 fingerprint와 순위를 검증한 뒤 같은 행의 값으로 응답한다. HIT에서 삭제되거나 프로필이 빠진 상품과 근거가 달라진 상품은 제외한다. 표시 전용 변경은 다음 읽기에서 반영된다. 유효 후보가 3개 이상이면 기존 평가를 재사용한다. 모자라면 기존 생성 정책을 따른다. MISS에서 평가 이후 재검증이 실패하면 발행하지 않고 기존 크레딧 복구를 적용한다. 조회 또는 발행이 끝난 뒤 카탈로그가 다시 바뀌면 이미 읽은 일관된 결과를 반환하고 다음 요청에서 변경을 검증한다.

| 경로 | 이전 상품 조회 | 변경 후 상품 조회 |
| --- | --- | --- |
| 정상 HIT | 평가 상품 근거 1회, 최종 3개 표시 1회 | 평가 상품 통합 1회 |
| 일반 cold MISS | 후보 검색 1회, 전송용 근거 1회, 평가 결과 근거 1회, 최종 표시 1회 | 후보 검색 1회, 전송용 근거 1회, 평가 결과 통합 1회 |

표는 캐시 자체 SQL, 공유 생성 한도, 차감/완료 및 이미지 projection을 제외한다. 만료·무효 후보를 검사하거나 경합 뒤 캐시를 재확인하는 기존 분기에는 추가 통합 조회가 생길 수 있다. Gemini에 제시할 최대 40개는 이전처럼 근거만 읽는다. 통합 조회 대상은 이미 평가된 최대 10개다. 조인 키는 SAKE 번호, 추천 프로필 PK(사케 번호), 양조장 PK이며 기존 1:1/다대일 JOIN을 재사용한다. 이미지 식은 기존 스칼라/EXISTS 프로젝션을 재사용하므로 행을 늘리는 JOIN이나 앱 N+1은 없다. 기존에는 최종 3개에만 계산한 이미지 식이 이제 최대 10개에 적용된다. 별도 실행계획이나 지연시간 개선 수치는 실측하지 않았다. [Mapper SQL](../../backend/src/main/resources/mapper/recommend/RecommendMapper.xml) · [서비스](../../backend/src/main/java/com/sakezuki/backend/recommend/service/CandidateRecommendationService.java)

단일 SQL은 별도 커넥션 유지 없이 한 시점으로 충분하다. 두 SELECT를 유지한 채 짧은 읽기 전용 트랜잭션을 여는 대안은 MyBatis에서 같은 세션·연결 및 일관 읽기를 사용해야 하고, MySQL READ COMMITTED에선 같은 트랜잭션에도 서로 다른 스냅샷을 볼 수 있다. 잠금과 트랜잭션을 추가하는 대신 한 SELECT로 처리했다. 추천 분석·평가 호출은 크레딧 예약/완료 DB 트랜잭션 밖에 있으며 카탈로그 쿼리나 행 잠금을 유지하지 않는다. 단, Blue/Green의 기존 공유 생성 가드는 Gemini 대기 구간에도 MySQL 세션 named lock을 위한 autocommit 연결 하나를 점유한다. 이 조건은 변경 전부터 존재하며, 제거하면 교차 슬롯 상호배제 계약이 바뀐다. 본 수정은 새로운 연결 점유를 추가하지 않는다. [공유 생성 가드](../../backend/src/main/java/com/sakezuki/backend/recommend/service/SharedGenerationBudget.java)

기존 `CandidateFacts` 근거 컬럼, SHA2 원천 입력, Java fingerprint 계산, 공용 평가 payload·namespace·TTL·fencing을 유지한다. `food-ko-v2`, PROMPTS, RETRIEVAL과 Blue/Green recommendationContract 버전 및 V29 스키마가 유지된다. 상품명·이미지·fingerprint를 Gemini 전송에 추가하지 않는다. 순위와 공개 응답 DTO도 같다. 유료 스냅샷·30일 무료 재열람, 이미지 권리 철회 후 현재 이미지 projection을 재사용한다. [기존 추천 계약](../development/RECOMMEND-NEXT-01B_CANDIDATE_RANKING.md) · [이미지 projection](../../backend/src/main/java/com/sakezuki/backend/image/RecommendationImageProjection.java)

## 결정적 회귀와 인수인계

실제 격리 MySQL에서 별도 autocommit 연결이 카탈로그 및 프로필 산도를 1.4에서 2.1로 바꾸고 상품명도 변경한다. HIT는 상품 SELECT 완료 훅, MISS는 cache publish를 SQL로 확인한 직후의 순위 시작 훅에 결부한다. Sleep 없이 동일 테스트 두 건이 기준 코드에서 모두 실패했다. 추천 이유는 산도 1.4였고 표시 산도는 2.1이었다. 수정 경로는 해당 응답에서 이전 이름·이전 산도를 함께 반환하고, 다음 HIT에서 변경/누락 후보를 제외한다. 평가 응답 직후와 최종 SELECT 사이의 변경도 별도로 검증해 cache publish 실패·크레딧 복구를 확인한다. [회귀 테스트](../../backend/src/test/java/com/sakezuki/backend/auth/CreditMySqlIntegrationTests.java)

직접 검증은 DTO 매핑 1건, 기존 순위·입력 31건, 루프백 외부 필드 1건 및 격리 MySQL 7건이 통과했다. MySQL에는 새 HIT/MISS·재검증 실패와 기존 크레딧·캐시 세대 fencing·공유 생성 가드 계약을 포함한다.

독립 QA는 위 HIT/MISS 재현, v2 캐시의 이동 없는 재사용, 원래 순위와 40/10 상한, Hikari와 named lock 경계를 확인한다. Seed MOCK에서 72개 카탈로그 fixture, 16회 모의 전송, 개인화와 WARM 추가 전송 0회를 확인했다. HIT 계측에는 통합 조회만, 신규 cold MISS에는 후보 검색·전송 근거·통합 조회가 함께 기록됐다. 임시 DB 컨테이너·네트워크와 로컬 빌드 산출물을 정리하고 실행 증적을 보존했다. 실제 Gemini와 countTokens는 요청하지 않는다. 후속 02B 설명, 03 운영 타임아웃·재시도·비용 등은 별도다.

## OPS-NEXT-01

다음 우선순위는 OCI 운영 업데이트와 DB 마이그레이션 자동화다. 문서 기준은 AlwaysFree-A1-2, OPS-03 Blue, MySQL Flyway V25 및 Jenkins·Nginx Blue/Green이다. 저장소는 V29이며 실제 운영 상태는 재조회하지 않았다. 기존 자동 배포의 migration tree 게이트는 유지한다. 다음 작업은 변경 감지, 별도 migrator 계정, 운영 백업과 격리 복원, Jenkins 승인 단계, 승인된 마이그레이션 실행, 데이터 대사와 Flyway validate, 호환 슬롯 전환·롤백 및 실패 복구 순서를 설계한다. 런타임 계정에 DDL 권한을 추가하지 않는다. 최신 운영 배포와 공개 서비스 활성화의 승인 범위는 구분한다. [OCI 기준선](../operations/OCI_CICD_RUNTIME.md) · [Jenkins/Blue-Green](../operations/JENKINS_BLUE_GREEN.md)
