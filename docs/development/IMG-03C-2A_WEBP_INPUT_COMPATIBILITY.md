# IMG-03C-2A WebP 입력과 카탈로그 이미지 이관 기반

## 기준선 및 관측 출처

작업 시작 main은 PR #25 병합 커밋 `ff1e1698b16e7cc3f3a331ff66cf51ce5e41d26b`였다. 시작 시 열린 PR #26의 조사 HEAD `c2c5ba34c614d418efce54dd7e1efe885769f70d`와 동일 SHA CI 성공을 확인했다. 작업 중 PR #26이 병합되어 최종 작업 기준을 원격 main `9ab0e2d29f21f0b93344bc3e2012f92f93b9008b`로 갱신했다. [PR #25](https://github.com/ki-sd/SakeZuki/pull/25) · [PR #26](https://github.com/ki-sd/SakeZuki/pull/26) · [PR #26 CI](https://github.com/ki-sd/SakeZuki/actions/runs/46402650175)

사용자가 제공한 Antigravity 독립 실측의 오프라인 결과는 전체 10,337행, URL 보유 4,037·미보유 6,300, JPG 3,880·PNG 157이다. 후보 생성 4,037, 변환 불가·중복 파일명·중복 source ID·후보 URL 충돌은 각각 0이다. 독립 Python 파서와 Node 결과는 10,337행 일치로 보고됐다.

Antigravity 환경은 DNS·HTTPS/TLS 연결에 성공했다. `robots.txt`는 200, 구 URL 3개는 404, 신규 표본 19개는 200·디코딩 성공이었다. 표본은 모두 WebP 400×600px이며 SHA-256 중복은 0, 총 159,922B, 최소 5,268B, 중앙값 8,260B, 평균 약 8,417B, 최대 15,978B였다. 확률표본이 아니므로 전체 복구율의 추정치로 쓰지 않는다.

| 상품 ID | w=400 | w=800 | 독립 관측 |
| --- | ---: | ---: | --- |
| 5681 | 12,032B | 12,032B | 400×600, 바이트·SHA-256·RGB 픽셀 일치. 1200·1600은 404 |
| 346 | 10,304B | 10,304B | 해상도·SHA-256 일치 |
| 6917 | 7,122B | 12,058B | 둘 다 400×600, 인코딩·SHA-256 차이 |

일부 실측 요청은 `Accept: image/jpeg,image/png`에도 WebP를 반환했다. URL 확장자와 Accept는 포맷 판정 근거에서 제외한다. robots 허용 범위와 이미지 자동 수집·복제·변환·R2 저장·공개 배포·상업 사용 권리는 별개다. 권리는 아직 미확인 상태다. 운영사는 共創株式会社, 이미지 권리 문의는 `info@sake-guide.com`이다. Codex가 수행한 것은 합성 이미지, 모의 HTTP/저장소, 오프라인 시드 및 격리 MySQL 검증이다. [공식 문의](https://sake-guide.com/ja/contact)

## Phase 0 및 DB 판단

| 질문 | 코드와 SQL 근거 |
| --- | --- |
| 원본 WebP MIME 기록 가능 여부 | V10의 `IMAGE_ASSET.original_mime` ENUM은 `image/jpeg`, `image/png`만 허용한다. 격리 MySQL 테스트에서 `image/webp`가 거부됐다. |
| 원본 WebP SHA-256 보존 | `original_sha256`의 64자리 16진수는 포맷 독립적이다. 올바른 MIME과 쌍을 이뤄야 참된 원본 증거가 된다. Tools 결과는 원본 WebP MIME·길이·해상도·해시를 그대로 반환한다. |
| 저장 계층 호환성 | 기존 `VerifiedImageStorage`가 최종 JPEG/PNG를 검증하고 조건부 PUT, GET, MIME·길이·SHA 및 캐시 메타데이터 확인을 수행한다. 객체 키는 WebP 버전 `image-v2`와 최종 해시를 사용한다. |
| 원본·픽셀·저장 객체 구분 | `ImageTransform.Output`의 `original`과 `transformed`는 별도 측정값이다. 중간 디코딩 픽셀에서 최종 포맷을 한 번 인코딩한다. Tools 결과에는 요청·최종 URL, 매핑과 권리 증거 참조도 남는다. |
| 기존 V10 의미와 DB 무변경 | V10은 외부/업로드에서 받은 실제 원본을 `original_*`로 기록하고 최종 결과를 `transformed_*`로 기록한다. WebP와 JPEG/PNG를 모두 정확하게 기록하는 자산 INSERT는 현 스키마에서 불가하다. |
| 기존 출처·원장 재사용 | V6의 source 식별자는 상품을 연결한다. V10 `evidence_ref` 및 권리 이벤트는 검수 자료를 참조할 수 있지만, 현재 코드에는 외부 원본 정보를 자산과 불변으로 묶는 승인 증거 원장이 없다. 계획 JSON과 해시는 신뢰된 원장을 구성하지 않는다. |
| 사용자 업로드 | Backend 업로드 MIME 제한과 `ImageTransform.convert`, V11 STAGING 검증은 JPEG·PNG만 허용한다. WebP 진입점은 도구의 외부 Guide 경로만 호출한다. |
| 공개 VIEW/API | V10 및 V11의 공개·검수 VIEW와 Backend/Frontend의 이미지 응답은 검증된 `transformed_mime`를 사용한다. 출력 포맷을 유지하면 향후 원본 MIME 확장에도 VIEW·API의 포맷 변경은 필요하지 않다. |

**A**는 V10의 ENUM 때문에 원본 WebP 등록이 차단된다. **B**는 별도의 신뢰된 원본 증거 원장과 정규화 범위에 대한 계약 변경이 필요하며, 현재 존재하는 참조 컬럼과 dry-run만으로는 원본과 자산을 충분히 묶을 수 없다. JPEG를 외부 원본으로 다시 기록하지 않는다.

**C 최소안**은 사용자 승인 후 신규 Flyway 버전에서 `IMAGE_ASSET.original_mime`에 `image/webp`를 추가하고, `original_sha256`에는 실제 WebP 바이트의 해시를 유지하는 것이다. 기존 JPEG·PNG 열거 순서, `transformed_mime`, 키, FK, VIEW, 운영 역할을 보존한다. 이관 원장의 출처·권리와 `evidence_ref`를 연결한다. 승인 전에는 ALTER를 수행하지 않는다. 운영 적용을 논의할 때 MySQL 8.4의 메타데이터 잠금·복제·재실행 위험과 온라인 DDL 가능성을 격리 환경에서 재고한다. WebP 등록 후 ENUM을 되돌리면 값이 손실될 수 있으므로 백업·복구 및 하위 버전 읽기를 먼저 검증한다.

## 디코더와 보안 경계

- TwelveMonkeys `com.twelvemonkeys.imageio:imageio-webp:3.15.3`을 고정했다. Maven jar의 ImageReader SPI 및 순수 Java VP8/VP8L 구현을 확인했다. BSD 3-Clause 고지를 공통 jar에 넣었다. GitHub Advisory DB에서 해당 Maven 패키지/버전 조회 결과는 0건이었다. 알려진 목록을 조회한 시점의 결과다. [Maven](https://central.sonatype.com/artifact/com.twelvemonkeys.imageio/imageio-webp/3.15.3) · [릴리스](https://github.com/haraldk/TwelveMonkeys/releases/tag/twelvemonkeys-3.15.3)
- JDK 21 기본 ImageIO는 WebP reader를 제공하지 않는다. 검토한 Sejda WebP ImageIO 0.1.6은 네이티브 라이브러리 빌드·패키징이 필요하다. 선택한 구현은 JNI·별도 프로세스가 없으며 JDK의 `java.desktop`과 기존 JPEG/PNG 인코더를 사용한다. ImageIO 전역 등록 순서와 별개로 WebP 처리에서 공급자 SPI를 명시적으로 선택한다. Linux x64에서 실제 Spring Boot nested jar 및 Tools를 검증했다. Windows x64와 OCI ARM64 실기 결과는 없다. [Sejda 구현](https://github.com/sejda-pdf/webp-imageio)
- MIME 정규화 후 실제 RIFF/WEBP, 선언 길이, unsigned chunk 길이·zero padding, VP8/VP8L 프레임 헤더, VP8X 캔버스·feature flags와 chunk 배치를 검사한다. 허용 정적 구조만 디코딩하고 애니메이션·알 수 없는 chunk·비일관 헤더를 거부한다. WebP 디코더가 지원하지 않는 비압축 `ALPH`는 거부한다. VP8L이나 압축 `ALPH`는 투명도를 보존한다. VP8L alpha 힌트와 무관하게 실제 픽셀을 확인한다. [WebP 컨테이너 규격](https://developers.google.com/speed/webp/docs/riff_container)
- 최대 입력·출력 12MiB, 원본 한 변 8,192px 및 16MP를 적용한다. 프레임과 캔버스를 디코딩 전에 검증하고 reader 크기·결과·경고를 재검사한다. WebP 디코딩·인코딩은 JVM당 1개다. 출처 허용 가드, 승인된 리디렉션, 고정 DNS 대상, 바이트 한도와 HTTP 타임아웃은 기존 `SecureImageDownload`를 사용한다.
- ICCP·EXIF·XMP는 디코딩에 앞서 제거한다. EXIF 방향은 적용하지 않고 래스터 방향을 유지한다. ICC 색보정이 필요한 비 sRGB 물품은 색이 다르게 보일 수 있다. 승인 표본에서 방향·색을 검수할 때 이 정책을 검토한다. 메타데이터가 있어도 원본 해시는 전체 원본 바이트로 계산한다.

## 변환과 우선 URL 정책

WebP에서 투명 픽셀이 없으면 JPEG 0.95, 있으면 배경 합성 없이 PNG로 인코딩한다. 긴 변은 최대 1,200px, 업스케일은 0건이다. 기존 JPEG/PNG는 `image-v1`이며 JPEG 품질 0.86과 PNG 처리 경로를 보존한다. WebP는 `image-v2`로 구분하고 객체 키·무결성 검증에는 최종 포맷만 사용한다. 같은 입력의 반복 결과와 조건부 PUT 재사용은 합성 저장소에서 검증했다.

400×600 합성 라벨의 WebP 원본은 9,438B다. RGB PSNR은 디코딩한 WebP 픽셀 대비 값이다. 확대 비교에서 세 후보 모두 작은 글자를 읽을 수 있었으며, 이 표본의 작은 문자와 적색·청색 경계 보존에 가중치를 두어 0.95를 선택했다. 실제 상품의 용량과 가독성을 대표하는 수치는 아니다.

| JPEG 품질 | 바이트 | RGB PSNR |
| --- | ---: | ---: |
| 0.86 | 23,645 | 39.920 dB |
| 0.90 | 26,412 | 41.583 dB |
| 0.95 | 32,647 | 43.781 dB |

`GuideImageUrls`는 V2의 정확한 legacy HTTPS 호스트·경로에서 맨 앞 `big_` 한 번만 제거한다. query·fragment·userinfo·포트·인코딩·traversal을 거부하고 파일명과 확장자의 대소문자를 보존한다. Java 테스트에서 V2 10,337행과 4,037 URL 모두를 검증했다. 후보 충돌은 0건이며 사용자 확인 3건의 w=400과 이에 대응하는 w=800 주소를 대조했다. PR #26의 Node 분석기도 같은 V2 통계를 재현했다.

`ImagePipeline.processGuide`는 먼저 w=800에 대한 신뢰된 `ImageApproval.Authority` 검수를 요구한다. 404 또는 포맷·디코딩 실패 시에만 w=400을 고려하고, w=400에 대해 다시 독립적으로 승인 범위를 조회한다. 401/403, 410, 429, Retry-After, 네트워크 오류, 안전 한도 위반, 애니메이션, 승인 누락·철회 또는 저장 실패는 해상도 대체 사유가 아니다. 승인 목록에 두 URL이 있어도 리디렉션으로 상대 폭을 먼저 요청하는 경로는 막는다. 상태와 파일 바이트는 모의 HTTP·저장소에서만 검증했다.

## 실행 경계와 독립 QA

이번 PR은 포맷 정규화, 후보 선택 및 객체 계약 검증이다. IMG-03C-1 dry-run 형식, V1–V14, VIEW·운영 역할, UGC 입구와 공개 UI를 유지한다. 원본 WebP·최종 JPEG/PNG의 증거는 처리 결과에서 확인할 수 있다. 영속 감사 원장과 실행 승인, 격리 실행 스위치, 재개와 lease/fencing, V9 잠금 및 V10 DB 연결은 IMG-03C-2B에서 설계·검증한다. 실제 이미지 이관은 원본 추적 변경 승인과 이미지별 이용 권리 문서가 선행 조건이다.

로컬에서는 Tools의 `bash ./gradlew --no-daemon :image-core:cleanTest cleanTest test`, Backend의 `bootJar`, `python3 scripts/test_auth_integration.py --e2e`로 검증한다. 독립 QA는 RIFF 경계·알파·메타데이터, 단일 인코딩과 품질 표본, Retry-After 및 권리별 fallback, V10 ENUM 거부, UGC 유효 WebP 415, nested bootJar에서의 정적 WebP 디코딩을 집중 재현한다. 운영 ARM64 및 실제 R2 실기는 별도 승인 이후에 진행한다.

로컬 JVM 보고서에서 image-core 23, Tools 단위 105·MySQL 31, Backend 단위 28·MySQL 153개를 직접 확인했다. 합계 340개가 통과했고 실패·오류·스킵은 0이다. 실제 multipart 유효 WebP는 415이며 같은 회원의 PNG는 성공했다. 이전 반사 위조 테스트는 변환 버전 필드가 생성자에 추가돼 테스트 시그니처를 갱신했으며 위조 저장 거부 단언은 유지했다. Next.js production build, Frontend 단위 40, TypeScript, lint(기존 경고 3개), npm audit가 통과했다. headless JVM에서 Backend `bootJar`의 Spring Boot PropertiesLauncher를 통해 내장 `imageio-webp-3.15.3.jar`를 로드하고 합성 VP8을 JPEG, VP8X alpha를 PNG로 변환했다. Chromium과 동일 SHA 검증은 PR의 실행 결과를 참조한다.

## IMG-03C-2B 실행 경계

V15 원본 WebP MIME 확장 및 V16 개인 이용 실행·작업 모델을 적용한다. 사용자의 실행 승인과 제3자 공개 권리를 분리하고, 실제 외부 요청·개발 R2 실기는 별도 단계로 진행한다. [IMG-03C-2B 개인 실행기](IMG-03C-2B_CATALOG_IMAGE_EXECUTION.md)
