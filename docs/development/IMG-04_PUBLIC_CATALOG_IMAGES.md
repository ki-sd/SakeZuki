# IMG-04 카탈로그 이미지 공개 제공

사용자 제공 OCI 실측은 PR #35 병합·배포 `eb874b15d6111bf64b7324aa7a823595315492ac`, MySQL 8.4.13/V17, 사케 10,337건, 활성 회원 1번이다. Run `f5f902a1-8adf-498b-acda-b34dd0749771`은 4,036건 검증 완료, 원본 HTTP 404 1건, 대기·실행 중 0건, 약 9,850초로 종료됐다. 운영자가 일반 공개 게시 및 서비스 내 이용 허가를 확인했다. 이번 검증은 격리 DB와 모의 저장소를 사용했다.

## 재사용과 권리

V16의 `CATALOG_IMAGE_JOB.delivery_id`가 가리키는 검증 객체를 그대로 사용한다. 해당 DB 행의 `storage_area`는 기존 계약에서 `DELIVERY`이고 실제 버킷은 `sakezuki-images-private-delivery`다. 공개 API는 공개 권리·활성 기본 링크·검증 메타데이터를 확인한 뒤, 그 상품·자산·객체에 일치하는 성공 작업이 있을 때만 PRIVATE_DELIVERY 읽기 클라이언트를 선택한다. 나머지 공개 자산은 기존 DELIVERY를 사용한다. 공개 경로의 조회 가능 여부는 `PUBLIC_WEB` 권리 이력이 결정한다. 비공개 제보 첨부와 기존 소유자 경로는 기존 권한 분기를 유지한다.

운영 SQL은 단일 트랜잭션에서 지정 Run의 소유자, 출처 식별자, 두 결과 건수, 검증 객체의 키·해시·크기, 신규 링크 충돌 여부를 확인한다. `PUBLISH <Run UUID>` 확인과 증빙 참조를 받아 `PUBLIC_WEB` 권리와 기본 링크를 함께 기록한다. 기존 권리 이력과 충돌하거나 다른 이미지 링크가 있으면 변경 전 전체를 중단한다. 동일 증빙의 현재 링크는 재실행 시 건너뛴다. 커밋 전 연결이 끊기면 MySQL이 롤백하며, 커밋 후 결과가 불명확하면 `check`로 확인 후 같은 인수로 재실행한다. 공개 권리 철회나 만료는 기존 모델로 처리하며 같은 명령을 반복해도 철회된 권리를 복구하지 않는다. 신규 Flyway, 버킷 ACL 변경, 객체 복사, 삭제 또는 재변환은 필요 없다.

## OCI 반영 및 전체 공개

병합 및 운영 변경 승인 후 기존 운영 checkout에서 진행한다. 기존 Backend의 `IMAGE_PRIVATE_DELIVERY_R2_*` 설정과 그 버킷에 한정된 읽기 전용 토큰을 재사용한다. 읽기 전용 토큰이 없다면 `sakezuki-images-private-delivery`에 한정한 Object Read Only 토큰 한 개를 생성한다. Worker 쓰기 키를 Backend에 설치하지 않는다. 기존 DELIVERY 및 STAGING 설정은 별도 용도로 계속 사용한다.

```dotenv
IMAGE_PRIVATE_DELIVERY_R2_ENDPOINT=<기존 R2 계정 HTTPS 엔드포인트>
IMAGE_PRIVATE_DELIVERY_R2_BUCKET=sakezuki-images-private-delivery
IMAGE_PRIVATE_DELIVERY_R2_REGION=auto
IMAGE_PRIVATE_DELIVERY_R2_ACCESS_KEY_ID=<버킷 전용 읽기 토큰>
IMAGE_PRIVATE_DELIVERY_R2_SECRET_ACCESS_KEY=<버킷 전용 읽기 시크릿>
```

기존 Compose 구성을 사용한다. 새 Backend를 기동하고 필수 설정과 readiness를 확인한 뒤 링크를 공개한다.

```bash
cd /home/ubuntu/SakeZuki
git status --short
git switch main
git pull --ff-only origin main
dc() { sudo -n docker compose -p sakezuki -f docker-compose.yaml -f /home/ubuntu/sakezuki-local.yaml "$@"; }
dc config --quiet
dc build backend
dc up -d --no-deps --no-build --pull never backend
dc exec -T nginx nginx -t
dc exec -T nginx nginx -s reload
dc exec -T backend sh -ec '
  test "$IMAGE_PRIVATE_DELIVERY_R2_BUCKET" = sakezuki-images-private-delivery
  test -n "$IMAGE_PRIVATE_DELIVERY_R2_ENDPOINT"
  test -n "$IMAGE_PRIVATE_DELIVERY_R2_ACCESS_KEY_ID"
  test -n "$IMAGE_PRIVATE_DELIVERY_R2_SECRET_ACCESS_KEY"
'
SAKEZUKI_URL='https://실제-운영-도메인'
curl -fsS "$SAKEZUKI_URL/api/health/ready"
```

운영 DB의 기존 복구 절차를 확인한 뒤 아래 값을 입력한다. `EVIDENCE_REF`는 운영자가 승인한 공개 게시 권리 증빙의 내부 식별자다. 알파벳·숫자 및 `._:/-`를 사용할 수 있다. 약정에 종료일이 있으면 각 명령 끝에 UTC `'YYYY-MM-DD HH:MM:SS'`를 동일하게 붙인다.

```bash
OPERATING_SCHEMA='확인한_운영_스키마'
RUN='f5f902a1-8adf-498b-acda-b34dd0749771'
EVIDENCE_REF='승인된_증빙_참조를_ASCII로_입력'
bash scripts/publish_catalog_images.sh check "$OPERATING_SCHEMA" "$RUN" 1 4036 1 "$EVIDENCE_REF"
bash scripts/publish_catalog_images.sh publish "$OPERATING_SCHEMA" "$RUN" 1 4036 1 "$EVIDENCE_REF"
```

`check`는 공개 행을 작성하지 않고 대상과 충돌, 404의 `sake_no`, `source_id`, `SOURCE_HTTP_404`를 표시한다. 원본 주소를 다시 요청하지 않는다. 승인된 한 건의 실패는 건수 검사에 포함하고 공개 링크에서는 제외한다. 해당 상품의 기존 프런트엔드 fallback을 유지한다. 최초 전환이 완료되면 `verified_images=4036`, `new_public_links=4036`을 기대한다. 동일한 재실행은 `reused_public_links=4036`, `new_public_links=0`을 반환한다.

## 화면 확인 및 요청량

마이그레이션 상태 디렉터리의 `operating-manifest.json`에서 검증된 성공 상품 번호 하나를 선택한다. 다음 요청은 운영 전환 승인 이후에만 실행한다.

```bash
SAMPLE_SAKE_NO='검증된_성공_상품_번호'
image_route=$(curl -fsS "$SAKEZUKI_URL/api/sake/$SAMPLE_SAKE_NO" |
  python3 -c 'import json,sys; p=json.load(sys.stdin)["imageUrl"]; assert p.startswith("/api/images/sakes/"); print(p)')
curl -fsS -D - -o /dev/null "$SAKEZUKI_URL$image_route"
```

확인 결과는 HTTP 200, `image/png` 또는 `image/jpeg`, `nosniff`, 기존 `no-store`다. 시크릿 창에서 홈페이지 검색과 상세 화면에 같은 이미지가 표시되는지 보고, 회원 세션에서도 확인한다. 404 상품은 이미지가 없을 때 기존 대체 그림을 표시한다. 전환 자체의 R2 요청과 추가 저장량은 각각 **0건**, **0바이트**다. 일반 열람은 유효 이미지당 보통 기존과 같은 R2 GET 1회다. 예를 들어 20개 이미지가 모두 표시되는 목록은 SDK 재시도 및 재방문을 제외하면 20 GET이다. 익명 열람이 가능해진 뒤의 총 GET은 방문량과 실제 표시 건수에 따라 달라진다.
