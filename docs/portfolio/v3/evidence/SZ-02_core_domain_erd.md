# SZ-02 Core Domain ERD 증빙

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af` · [DOT 원본](../source/SZ-02_core_domain_erd.dot) · [렌더링 SVG](../rendered/svg/SZ-02_core_domain_erd.svg) · [PNG](../rendered/png/SZ-02_core_domain_erd.png)

## 카디널리티 대조

끝점의 표기는 반대편 엔티티의 한 행에 대응하는 행 수다. 아래 표는 FK를 가진 행에 대해 가능한 부모 수와 부모 1행에 대해 가능한 자식 수를 적었다.

| 부모 → 자식 | FK | 부모 수 | 자식 수 | Flyway 근거 |
| --- | --- | --- | --- | --- |
| BREWERY → BRAND | `BRAND.brewery_no` | 1 | 0..* | V1 `bd_brno_fk`, NOT NULL |
| BREWERY → SAKE | `SAKE.brewery_no` | 1 | 0..* | V1 `sk_brno_fk`, NOT NULL |
| BRAND → SAKE | `SAKE.brand_no` | 0..1 | 0..* | V1 `sk_bdno_fk`, NULL 허용 |
| SAKE → SAKE_RECOMMEND_PROFILE | `SAKE_RECOMMEND_PROFILE.sake_no` | 1 | 0..1 | V1 `srp_sake_fk`, PK 겸 NOT NULL FK, `ON DELETE CASCADE` |
| BREWERY → BREWERY_SOURCE | `BREWERY_SOURCE.brewery_no` | 1 | 0..* | V6 `fk_brewery_source_catalog`, NOT NULL |
| BRAND → BRAND_SOURCE | `BRAND_SOURCE.brand_no` | 1 | 0..* | V6 `fk_brand_source_catalog`, NOT NULL |
| SAKE → SAKE_SOURCE | `SAKE_SOURCE.sake_no` | 1 | 0..* | V6 `fk_sake_source_catalog`, NOT NULL |

- `SAKE`의 두 FK는 각각 대상의 `no`를 참조한다. Flyway SQL의 FK 제약으로는 `SAKE.brewery_no`와 참조한 `BRAND.brewery_no`의 일치가 강제되지 않는다. [V1]
- 출처 테이블마다 `UNIQUE(source_system, external_key)`는 값이 있는 외부 키의 시스템별 중복을 막는다. `external_key`는 NULL을 허용하고, `SAKE_GUIDE`는 CHECK로 값이 있는 키를 요구한다. [V6]
- 출처 테이블마다 `UNIQUE(<catalog>_no, source_system, keyless_slot)`를 둔다. `keyless_slot`은 외부 키가 없을 때 1, 있을 때 NULL이므로, 카탈로그 행·출처 시스템당 키 없는 행은 최대 하나다. [V6]
- V7은 기존 식별자를 출처 테이블로 백필한다. V8은 `BREWERY`, `BRAND`, `SAKE`의 레거시 `source_id`를 NULL 허용으로 바꾸고 기존 UNIQUE를 유지한다. [V7] · [V8]
- V13은 NULL 허용 `approval_name_key`와 양조장 단일 UNIQUE, 브랜드·사케의 `UNIQUE(brewery_no, approval_name_key)`를 추가한다. 추천 프로필의 수치 컬럼 정밀도를 바꾸며 PK/FK는 유지한다. [V13]

[V1]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V1__initial_schema.sql
[V6]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V6__catalog_source_tables.sql
[V7]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V7__backfill_catalog_sources.sql
[V8]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V8__allow_catalog_rows_without_legacy_source_id.sql
[V13]: https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V13__catalog_submission_approval.sql

## 렌더링과 검증

Cloud의 Graphviz `dot` 2.42.4를 사용했다. 저장소 루트에서 실행한다.

```sh
cd docs/portfolio/v3
dot -Tsvg source/SZ-02_core_domain_erd.dot -o rendered/svg/SZ-02_core_domain_erd.svg
dot -Gdpi=144 -Tpng source/SZ-02_core_domain_erd.dot -o rendered/png/SZ-02_core_domain_erd.png
```

Chromium에서 SVG를 열어 엔티티 7개, 범례 1개와 관계선 7개를 확인했다. 관계 양끝의 카디널리티가 위 표와 일치하며 SVG 텍스트 및 경로의 viewBox 이탈은 0건이었다. DB 접속 없이 고정 SHA의 Flyway SQL을 정적으로 대조했다. 핵심 카탈로그 ERD로 범위를 잡아 회원, 이미지, 추천 이력, 제보 등 주변 테이블은 도식에서 생략했다.
