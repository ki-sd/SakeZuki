import { test, expect } from "@playwright/test";
import { randomUUID } from "node:crypto";

test("public search home and both editorial pairing directions work without paid requests", async ({ page }) => {
    const paid: string[] = [];
    const privateImages: string[] = [];
    await page.route("**/api/sake/5", async route => {
        const response = await route.fetch();
        await route.fulfill({ response, json: {
            ...await response.json(),
            imageUrl: "/api/user/catalog-images/5/d7593b60-e309-48f0-9344-48ad18ad4f52",
        } });
    });
    page.on("request", request => {
        const path = new URL(request.url()).pathname;
        if (path.startsWith("/api/recommend/")) paid.push(request.url());
        if (path.startsWith("/api/user/catalog-images/")) privateImages.push(request.url());
    });
    await page.goto("/");
    await expect(page).toHaveTitle(/SakeZuki/);
    await expect(page.getByRole("heading", { level: 1 })).toContainText("사케 찾기");
    await page.keyboard.press("Tab");
    await expect(page.getByRole("link", { name: "본문으로 건너뛰기" })).toBeFocused();
    await page.keyboard.press("Enter");
    await expect(page.locator("main")).toHaveAttribute("id", "main-content");
    await expect(page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "사케 목록" })).toHaveAttribute("href", "/");
    const menu = page.getByRole("navigation", { name: "주 메뉴" });
    await expect(menu.locator('a[href="/examples"]')).toHaveCount(0);
    await menu.getByRole("link", { name: "페어링" }).click();
    const examplesLink = page.locator("main").getByRole("link", { name: "추천 예시", exact: true });
    const privateImageDetail = page.waitForResponse(response => new URL(response.url()).pathname === "/api/sake/5");
    await examplesLink.click();
    await expect(page).toHaveURL("/examples");
    await expect(menu.locator('a[href="/examples"]')).toHaveCount(0);
    expect((await privateImageDetail).ok()).toBe(true);
    await expect(page.getByText("실제 사케 정보를 바탕으로 직접 작성한 예시입니다. 로그인 없이 무료로 볼 수 있습니다.", { exact: true })).toBeVisible();
    const examples = await (await page.request.get("/api/examples/recommendations")).json();
    expect(examples).toHaveLength(4);
    for (const example of examples) {
        expect(example.sourceType).toBe("EDITORIAL_SAMPLE");
        await page.getByRole("button", { name: example.title, exact: true }).click();
        await expect(page.getByRole("button", { name: example.title, exact: true })).toHaveAttribute("aria-pressed", "true");
        await expect(page.getByText(/로그인 없이 무료로 볼 수 있습니다/)).toBeVisible();
        const items = example.selectedSake ? example.foods : example.sakes;
        for (const item of items) await expect(page.getByText(item.reason, { exact: true })).toBeVisible();
        if (example.slug === "grilled-fish" || example.slug === "junmai-food") {
            const image = page.getByRole("img", { name: "나오자네 특별 준마이", exact: true });
            await expect(image).toHaveAttribute("src", /^blob:/);
            await expect.poll(() => image.evaluate((node: HTMLImageElement) => node.naturalWidth)).toBeGreaterThan(0);
        }
    }
    expect(privateImages).toHaveLength(0);
    expect(paid).toHaveLength(0);
    expect((await page.request.get("/api/user/recommendations/not-owned")).status()).toBe(401);
});

test("mobile search remains usable when the list is unavailable and examples are empty", async ({ page }) => {
    await page.setViewportSize({ width: 360, height: 800 });
    const list = (url: URL) => url.pathname === "/api/sake/list";
    await page.route(list, route => route.fulfill({ status: 503, json: {} }));
    await page.goto("/");
    await expect(page.getByText("사케 목록을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.")).toBeVisible();
    await expect(page.getByRole("textbox", { name: "사케 이름 검색" })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    await page.unroute(list);
    await page.route("**/api/examples/recommendations", route => route.fulfill({ status: 503, json: {} }));
    await page.goto("/examples");
    await expect(page.getByText("추천 예시를 불러오지 못했습니다.")).toBeVisible();
    await expect(page.getByRole("link", { name: "사케 탐색하기" })).toHaveAttribute("href", "/sake");
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
    await page.unroute("**/api/examples/recommendations");
    await page.route("**/api/examples/recommendations", route => route.fulfill({ status: 200, contentType: "application/json", body: "[]" }));
    await page.goto("/examples");
    await expect(page.getByText("아직 등록된 추천 예시가 없습니다.")).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
});

test("duplicate warning offers free history before an explicitly paid new request", async ({ page }) => {
    test.setTimeout(60000);
    // 분리 DB의 합성 캐시만 사용한다. 실회원 또는 외부 Gemini를 이용하지 않는다.
    expect(process.env.AUTH_TEST_FOOD, "Run scripts/test_auth_integration.py --e2e").toBeTruthy();
    await page.goto("/login");
    await page.getByRole("textbox", { name: "이메일", exact: true }).fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
    await page.getByLabel("비밀번호", { exact: true }).fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    // 다른 테스트 실행 순서에 기대지 않고 이 사용자의 기존 기록을 독립적으로 만든다.
    const csrf = await (await page.request.get("/api/auth/csrf")).json();
    const tokens = await page.request.post("/api/auth/refresh", { headers: { [csrf.headerName]: csrf.token } });
    expect(tokens.status()).toBe(200);
    const token = (await tokens.json()).accessToken;
    const original = await page.request.post("/api/recommend/sake", { headers: { Authorization: `Bearer ${token}`, "Idempotency-Key": randomUUID() }, data: { food: process.env.AUTH_TEST_FOOD! } });
    expect(original.status()).toBe(200);
    const paid: string[] = [];
    page.on("request", request => { if (new URL(request.url()).pathname === "/api/recommend/sake") paid.push(request.headers()["idempotency-key"]); });
    await page.goto("/recommend");
    const balance = page.getByText(/잔여 크레딧 \d+개/);
    await expect(balance).toBeVisible();
    const before = Number((await balance.textContent())!.match(/\d+/)![0]);
    await page.getByRole("textbox", { name: "음식", exact: true }).fill(`  ${process.env.AUTH_TEST_FOOD!}  `);
    await page.getByRole("button", { name: "추천받기", exact: true }).click();
    const notice = page.getByRole("region", { name: "같은 조건의 추천 기록이 있습니다" });
    await expect(notice).toBeVisible();
    expect(paid).toHaveLength(0);
    await page.getByRole("link", { name: "이전 결과 보기 (무료)", exact: true }).click();
    await expect(page.getByText("E2E 당시 추천 이유").first()).toBeVisible();
    await expect(page.getByText(`잔여 크레딧 ${before}개`, { exact: true })).toBeVisible();
    expect(paid).toHaveLength(0);
    await page.goto(`/recommend?food=${encodeURIComponent(process.env.AUTH_TEST_FOOD!)}`);
    await page.getByRole("button", { name: "추천받기", exact: true }).click();
    await expect(notice).toBeVisible();
    await page.getByRole("button", { name: "새로 추천받기 (1크레딧)", exact: true }).click();
    expect(paid).toHaveLength(0);
    await page.getByRole("button", { name: "차감하고 추천받기", exact: true }).dblclick();
    await expect(page.getByText("E2E 당시 추천 이유").first()).toBeVisible();
    await expect(balance).toContainText(`잔여 크레딧 ${before - 1}개`);
    expect(paid).toHaveLength(1);
});
