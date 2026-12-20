# SZ-01 System Architecture 증빙

Technical Source SHA `717f164e4ed5aeb936d743a1268698dde084e1af` · [Mermaid 원본](../source/SZ-01_system_architecture.mmd) · [렌더링 SVG](../rendered/svg/SZ-01_system_architecture.svg)

## 통신과 배포 근거

| 방향 | 기준 SHA에서 확인한 동작 | 근거 |
| --- | --- | --- |
| 브라우저 → Nginx | 페이지와 동일 출처 `/api` 요청이 HTTPS 진입점을 사용한다. | [HTTPS 템플릿](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/nginx/https.conf.template) · [브라우저 API 클라이언트](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/app/api/axios.ts#L5-L7) |
| Nginx → Next.js / Spring Boot | 페이지와 자산은 프런트엔드로, `/api/`, `/oauth2/`, `/login/oauth2/`는 백엔드로 전달한다. Blue/Green 배포 설정은 활성 슬롯의 upstream을 선택한다. Next.js의 API rewrite는 개발 모드 경로다. | [Nginx 라우팅](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/nginx/server.conf#L54-L59) · [운영 프록시 생성](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/prepare_proxy.py#L11-L15) · [upstream 생성](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/release.py#L155-L160) · [Next.js 설정](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/next.config.ts#L12-L19) |
| Spring Boot → MySQL | 두 슬롯이 공유 MySQL에 JDBC로 접근한다. MyBatis는 애플리케이션 데이터를, Spring Session JDBC는 공유 세션을 다룬다. Flyway는 스키마를 관리한다. | [슬롯 구성](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/slot.yaml) · [의존성](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/build.gradle) · [데이터 소스와 Flyway](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/application.yaml#L6-L25) · [세션 DDL](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/db/migration/V25__auth_session_management.sql) |
| 브라우저 → Google / NAVER, Spring Boot → Google / NAVER | 브라우저는 외부 제공자의 인가 화면으로 이동한다. OAuth 콜백은 Nginx를 통해 Spring Security가 처리하고, 백엔드는 제공자에 토큰과 사용자 정보 요청을 보낸다. | [OAuth 라우팅](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/nginx/server.conf#L55-L58) · [Spring Security OAuth](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/config/SecurityConfig.java#L55-L117) · [Google 등록](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/application.yaml#L38-L47) · [NAVER 등록](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/security/oauth/NaverOAuth.java#L60-L71) |
| 브라우저 → Turnstile, Spring Boot → Turnstile | 브라우저는 챌린지 위젯을 로드한다. 서버는 토큰을 Siteverify로 검증한다. | [위젯](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/frontend/components/onboarding/TurnstileWidget.tsx#L28) · [서버 검증](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/onboarding/TurnstileClient.java#L36) |
| Spring Boot → Gemini / R2 | 추천 서비스는 모델을 호출한다. 이미지 저장 클라이언트는 R2에 S3 API로 객체를 쓰고 읽는다. | [Gemini 설정](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/resources/application.yaml#L26-L35) · [추천 호출](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/src/main/java/com/sakezuki/backend/recommend/service/GeminiRecommendServiceImpl.java#L83-L92) · [R2 객체 처리](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/backend/image-core/src/main/java/com/sakezuki/imagecore/R2ImageStorage.java#L78-L121) |
| GitHub Actions → GHCR, Jenkins → GitHub Actions / OCI, OCI → GHCR / Nginx | Actions가 ARM64 이미지를 발행한다. Jenkins가 해당 릴리스 산출물을 검증·수신하고 제한된 SSH를 사용한다. OCI 드라이버는 정확한 digest의 이미지를 가져와 후보 슬롯을 준비하고 활성 upstream을 전환한다. | [ARM64 발행](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/.github/workflows/verify.yml#L143-L175) · [Jenkinsfile](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/Jenkinsfile) · [GitHub 게이트](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/github_gate.py) · [후보 기동 및 전환](https://github.com/ki-sd/SakeZuki/blob/717f164e4ed5aeb936d743a1268698dde084e1af/deploy/blue-green/release.py#L215) |

화살표는 요청, 호출 또는 배포 제어를 시작하는 쪽에서 대상을 향한다. OAuth 콜백은 브라우저의 HTTPS 진입 경로에 포함된다. 점선은 제공자 설정과 기능 조건에 따른 경로를 뜻한다. 가입, 데모, 개인화, 이미지 검수 플래그의 현재 운영 상태와 활성 슬롯의 색상은 이번 작업에서 실측하지 않았다.

## 렌더링과 검증

Mermaid CLI는 발견되지 않았다. Cloud에 설치된 `@oai/artifact-tool` 2.8.184의 Mermaid 번들(`mermaid.core-PF6TU7J5.mjs`)과 Playwright, Chromium 156.0.8078.79를 사용했다. 아래 어댑터는 메모리에서 번들의 Node 로더 접두부를 제거하고 Playwright 라우팅으로 모듈을 브라우저에 전달한다. 소스 구문을 `mermaid.parse`로 확인한 다음 `mermaid.render`가 반환하는 SVG를 그대로 저장했다.

<details>
<summary>Cloud 재현 명령 및 어댑터</summary>

저장소 루트에서 실행한다. `WORKSPACE`는 Cloud의 쓰기 가능한 작업 공간이다.

```sh
WORKSPACE=/workspace
mkdir -p "$WORKSPACE/sz-b01-work"
cat > "$WORKSPACE/sz-b01-work/render.cjs" <<'JS'
const { chromium } = require('playwright');
const fs = require('node:fs/promises');
const path = require('node:path');

async function main() {
  const chunks = path.join(process.env.NODE_PATH, '@oai/artifact-tool/dist/chunks');
  const [input, output] = process.argv.slice(2);
  const source = input ? await fs.readFile(input, 'utf8') : 'flowchart LR\nA --> B';
  const browser = await chromium.launch({ executablePath: '/usr/bin/chromium', args: ['--no-sandbox'] });
  try {
    const page = await browser.newPage();
    await page.route('http://mermaid.local/**', async route => {
      const file = new URL(route.request().url()).pathname.slice(1);
      if (!file) return route.fulfill({ contentType: 'text/html', body: '<!doctype html><html lang="en"><meta charset="utf-8"><title>Mermaid render</title><body></body></html>' });
      if (!/^[\w.-]+\.mjs$/.test(file)) return route.abort();
      const body = (await fs.readFile(path.join(chunks, file), 'utf8'))
        .replace(/^import \{ createRequire as __createRequire \} from "node:module"; const require = __createRequire\(import\.meta\.url\);\n/, '');
      await route.fulfill({ contentType: 'text/javascript', body });
    });
    await page.goto('http://mermaid.local/');
    const svg = await page.evaluate(async source => {
      const mermaid = (await import('/mermaid.core-PF6TU7J5.mjs')).default;
      mermaid.initialize({
        startOnLoad: false,
        securityLevel: 'strict',
        theme: 'base',
        deterministicIds: true,
        deterministicIDSeed: 'sakezuki-sz01',
        htmlLabels: false,
        flowchart: { htmlLabels: false, useMaxWidth: false, nodeSpacing: 33, rankSpacing: 54, diagramPadding: 20 },
        themeVariables: {
          fontFamily: 'DejaVu Sans, sans-serif',
          fontSize: '17px',
          primaryColor: '#eef5ff',
          primaryTextColor: '#142a43',
          primaryBorderColor: '#557295',
          lineColor: '#485e76',
          edgeLabelBackground: '#f4f7fa',
          clusterBkg: '#f7f9fc',
          clusterBorder: '#a2b4c8',
        },
      });
      const parsed = await mermaid.parse(source);
      if (parsed.diagramType !== 'flowchart-v2') throw Error('Unexpected diagram type: ' + parsed.diagramType);
      return (await mermaid.render('sz01', source)).svg;
    }, source);
    if (output) await fs.writeFile(output, svg + '\n');
    console.log('Mermaid parse/render PASS. SVG length:', svg.length);
  } finally {
    await browser.close();
  }
}
main().catch(error => { console.error(error); process.exitCode = 1; });
JS
export NODE_PATH=/opt/codex/runtimes/codex-primary-runtime/dependencies/node/node_modules
node "$WORKSPACE/sz-b01-work/render.cjs" \
  docs/portfolio/v3/source/SZ-01_system_architecture.mmd \
  docs/portfolio/v3/rendered/svg/SZ-01_system_architecture.svg
```

</details>

최종 SVG를 Chromium에서 `image/svg+xml`로 직접 열었다. 구성요소 13개와 범례 1개, 방향 화살표 15개가 표시됐다. 각 화살표의 SVG 경로 ID와 끝 marker를 Mermaid 원본 및 통신 근거와 대조했다. 영어 레이블, 박스, 경로와 화살표 끝을 화면에서 확인했고 SVG 텍스트 및 경로 경계 검사에서 viewBox 이탈은 0건이었다.
