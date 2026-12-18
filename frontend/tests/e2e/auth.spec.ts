import { test, expect, type APIRequestContext, type Page } from "@playwright/test";

async function csrfPost(request: APIRequestContext, path: string, data: unknown = {}) {
    const csrfResponse = await request.get("/api/auth/csrf");
    expect(csrfResponse.status()).toBe(200);
    const csrf = await csrfResponse.json();
    return request.post(path, { data, headers: { [csrf.headerName]: csrf.token } });
}

test("anonymous requests: CSRF, 401 and public sake API through the real proxy", async ({ request }) => {
    expect((await request.get("/api/user/me")).status()).toBe(401);
    expect((await request.post("/api/auth/login", { data: {} })).status()).toBe(403);
    expect((await csrfPost(request, "/api/auth/refresh")).status()).toBe(401);
    const list = await request.get("/api/sake/list"); expect(list.status()).toBe(200);
    const data = await list.json(); expect(data.list.length).toBeGreaterThan(0);
    expect((await request.get(`/api/sake/${data.list[0].no}`)).status()).toBe(200);
    expect((await request.post("/api/recommend/sake", { data: { food: " " } })).status()).toBe(401);
});

test("Google start and failed callback preserve routing through Next.js", async ({ request }) => {
    const start = await request.get("/oauth2/authorization/google", { maxRedirects: 0 });
    expect(start.status()).toBe(302);
    const destination = new URL(start.headers().location);
    expect(destination.origin).toBe("https://accounts.google.com");
    expect(destination.searchParams.get("redirect_uri")).toBe(`${process.env.AUTH_TEST_BASE_URL ?? "http://localhost:3000"}/login/oauth2/code/google`);
    expect(!!destination.searchParams.get("state")).toBe(true);
    expect(start.headers()["set-cookie"].includes("HttpOnly")).toBe(true);
    const failure = await request.get("/login/oauth2/code/google?error=access_denied&state=invalid", { maxRedirects: 0 });
    expect(failure.status()).toBe(302);
    expect(new URL(failure.headers().location).pathname).toBe("/login");
});

test("missing social session and callback cancellation show recovery links", async ({ page }) => {
    await page.goto("/signup/social");
    await expect(page.getByRole("link", { name: "소셜 로그인 다시 시작", exact: true })).toBeVisible();
    await page.goto("/login?error=oauth");
    await expect(page.getByRole("alert").filter({ hasText: "취소되었거나 실패" })).toBeVisible();
    await page.goto("/account");
    await expect(page).toHaveURL(/\/login\?returnTo=/);
});

test("phone input accepts only digits and inserts 3-4-4 hyphens", async ({ page }) => {
    // Only the one-time signup-info response is stubbed for this input-only test.
    await page.route("**/api/auth/social/signup-info", route => route.fulfill({ json: { provider: "GOOGLE", email: "form@example.invalid", name: "입력 테스트" } }));
    await page.route("**/api/auth/signup-policy", route => route.fulfill({ json: { socialEnabled: true, emailEnabled: true, termsVersion: "test", privacyVersion: "test", termsUrl: "/terms", privacyUrl: "/privacy" } }));
    await page.goto("/signup/social");
    const phone = page.getByRole("textbox", { name: "전화번호", exact: true });
    await phone.fill("010abc"); await expect(phone).toHaveValue("010");
    await phone.fill("01012345678"); await expect(phone).toHaveValue("010-1234-5678");
    await phone.fill("010-1234-5678"); await expect(phone).toHaveValue("010-1234-5678");
    await phone.fill("letters"); await expect(phone).toHaveValue("");
    await expect(phone).toHaveAttribute("inputmode", "numeric");
});

test("Google beta hides email registration and explains the onboarding grant", async ({ page }) => {
    await page.route("**/api/auth/signup-policy", route => route.fulfill({ json: {
        socialEnabled: true, emailEnabled: false, naverSignupEnabled: false, initialCreditOnSignup: false,
        termsVersion: "beta", privacyVersion: "beta", termsUrl: "/terms", privacyUrl: "/privacy",
    } }));
    await page.route("**/api/auth/social/signup-info", route => route.fulfill({
        json: { provider: "GOOGLE", email: null, name: "테스트" },
    }));
    await page.goto("/login");
    await expect(page.getByText("처음이라면 Google로 가입할 수 있습니다.")).toBeVisible();
    await expect(page.getByRole("link", { name: "일반 회원가입" })).toHaveCount(0);
    await expect(page.getByRole("button", { name: "이메일로 로그인" })).toBeVisible();
    await page.goto("/signup/social");
    await expect(page.getByText(/0크레딧으로 시작.*최초 10크레딧/)).toBeVisible();
    await expect(page.getByRole("button", { name: "가입 완료" })).toBeDisabled();
});

test("mobile Google signup requires both consents and can omit phone and address", async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 720 });
    await page.route("**/api/auth/social/signup-info", route => route.fulfill({
        json: { provider: "GOOGLE", email: "form@example.invalid", name: "Google 이름" },
    }));
    await page.route("**/api/auth/signup-policy", route => route.fulfill({
        json: { socialEnabled: true, emailEnabled: true, termsVersion: "terms-test", privacyVersion: "privacy-test", termsUrl: "/terms", privacyUrl: "/privacy" },
    }));
    // Capture the browser contract without an actual Google session.
    await page.route("**/api/auth/csrf", route => route.fulfill({ json: { token: "fixture", headerName: "X-CSRF-TOKEN" } }));
    await page.route("**/api/auth/social/signup", route => route.fulfill({ status: 422 }));
    await page.goto("/signup/social");

    await expect(page.getByRole("textbox", { name: "이메일", exact: true })).toHaveValue("form@example.invalid");
    const name = page.getByRole("textbox", { name: "이름", exact: true });
    await expect(name).toHaveValue("Google 이름");
    await name.fill("사용할 이름");
    await expect(page.getByRole("textbox", { name: /주소/ })).toHaveCount(0);
    const phone = page.getByRole("textbox", { name: "전화번호", exact: true });
    await expect(phone).toHaveValue("");
    await expect(phone).not.toHaveAttribute("required", "");
    await expect(phone).toHaveAccessibleDescription(/인증되지 않/);
    await expect(page.getByRole("link", { name: "이용약관", exact: true })).toHaveAttribute("href", "/terms");
    await expect(page.getByRole("link", { name: "개인정보 처리방침", exact: true })).toHaveAttribute("href", "/privacy");
    const finish = page.getByRole("button", { name: "가입 완료" });
    await expect(finish).toBeDisabled();
    await page.getByRole("checkbox", { name: /이용약관/ }).check();
    await expect(finish).toBeDisabled();
    await page.getByRole("checkbox", { name: /개인정보 처리방침/ }).check();
    await expect(finish).toBeEnabled();
    expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(320);

    const request = page.waitForRequest(request => new URL(request.url()).pathname === "/api/auth/social/signup"
        && request.method() === "POST");
    await finish.click();
    expect((await request).postDataJSON()).toEqual({
        name: "사용할 이름", termsVersion: "terms-test", privacyVersion: "privacy-test",
        termsAccepted: true, privacyAccepted: true,
    });
});

for (const width of [320, 768, 1440]) {
    test(`NAVER login and both signup headings at ${width}px`, async ({ page }) => {
        await page.setViewportSize({ width, height: 800 });
        let enabled = false;
        let preview = false;
        let provider: "GOOGLE" | "NAVER" = "GOOGLE";
        await page.route("**/api/auth/signup-policy", route => route.fulfill({ json: {
            socialEnabled: preview, emailEnabled: false, initialCreditOnSignup: false,
            naverLoginEnabled: enabled, naverSignupEnabled: enabled && preview,
            termsVersion: "fixture", privacyVersion: "fixture", termsUrl: "/terms", privacyUrl: "/privacy",
        } }));
        await page.route("**/api/auth/social/signup-info", route => route.fulfill({ json: {
            provider, email: provider === "GOOGLE" ? "fixture@example.test" : null, name: null,
        } }));
        await page.route("**/oauth2/authorization/naver", route => route.fulfill({ status: 200, body: "isolated" }));
        await page.goto("/login");
        await expect(page.getByRole("status").filter({ hasText: "기존 이메일 및 Google" })).toBeVisible();
        const naver = page.getByRole("button", { name: "네이버 로그인", exact: true });
        await expect(naver).toHaveCount(0);
        enabled = true;
        await page.reload();
        const google = page.getByRole("button", { name: "Google로 계속하기" });
        await expect(naver).toBeVisible();
        await expect(page.getByRole("button", { name: "이메일로 로그인" })).toBeEnabled();
        await google.focus();
        await page.keyboard.press("Tab");
        await expect(naver).toBeFocused();
        expect(await naver.evaluate(button => {
            const style = getComputedStyle(button);
            return { outline: style.outlineStyle, color: style.color, background: style.backgroundColor };
        })).toEqual({ outline: "solid", color: "rgb(255, 255, 255)", background: "rgb(3, 169, 77)" });
        await page.keyboard.press("Enter");
        await expect(page).toHaveURL(/oauth2\/authorization\/naver$/);
        preview = true;
        for (const name of ["Google", "네이버"]) {
            provider = name === "Google" ? "GOOGLE" : "NAVER";
            await page.goto("/signup/social");
            const heading = page.getByRole("heading", { name: name + " 회원가입" });
            await expect(heading).toBeVisible();
            const email = page.getByRole("textbox", { name: "이메일", exact: true });
            if (provider === "GOOGLE") await expect(email).toHaveValue("fixture@example.test");
            else {
                await expect(email).toHaveCount(0);
                await expect(page.getByText("이메일 없이 가입할 수 있습니다.")).toBeVisible();
            }
            await expect(page.getByRole("button", { name: "가입 완료" })).toBeDisabled();
            expect(await heading.evaluate(node => {
                const range = document.createRange();
                range.selectNodeContents(node);
                return new Set(Array.from(range.getClientRects(), rect => rect.top)).size;
            })).toBe(1);
            expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(width);
        }
    });
}

test("account and header support an authenticated member without email", async ({ page }) => {
    let email: string | null = null;
    await page.route("**/api/auth/csrf", route => route.fulfill({ json: {token: "fixture", headerName: "X-CSRF-TOKEN"} }));
    await page.route("**/api/auth/refresh", route => route.fulfill({ json: { accessToken: "fixture" } }));
    await page.route("**/api/user/me", route => route.fulfill({ json: { memberNo: 41, email, roles: ["ROLE_USER"] } }));
    await page.route("**/api/user/account", route => route.fulfill({ json: { name: "소셜 회원", balance: 0 } }));
    await page.route(/\/api\/user\/(recommendations|credits\/ledger)/, route => route.fulfill({ json: [] }));
    for (const width of [320, 768, 1440]) {
        await page.setViewportSize({ width, height: 800 });
        await page.goto("/account");
        const profile = page.getByRole("region", { name: "회원 정보" });
        await expect(profile.getByText("소셜 회원")).toBeVisible();
        await expect(profile).not.toContainText(/null|undefined|@/);
        await expect(page.getByRole("navigation", { name: "주 메뉴" }).getByRole("button", { name: "로그아웃" })).toBeVisible();
        expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(width);
    }
    email = "fixture@example.test";
    await page.reload();
    await expect(page.getByRole("region", { name: "회원 정보" }).getByText(email)).toBeVisible();
});

test("public legal pages are available while signup policy is disabled", async ({ page }) => {
    await page.setViewportSize({ width: 320, height: 720 });
    await page.route("**/api/auth/social/signup-info", route => route.fulfill({
        json: { provider: "GOOGLE", email: "form@example.invalid", name: "Google 이름" },
    }));
    await page.route("**/api/auth/signup-policy", route => route.fulfill({
        json: { socialEnabled: false, emailEnabled: false, termsVersion: "", privacyVersion: "", termsUrl: "", privacyUrl: "" },
    }));
    await page.goto("/signup/social");
    await expect(page.getByRole("alert").filter({ hasText: "현재 신규 가입을 받지 않습니다" })).toBeVisible();
    await expect(page.getByRole("button", { name: "가입 완료" })).toHaveCount(0);

    await page.goto("/login");
    await page.getByRole("link", { name: "이용약관" }).click();
    await expect(page.getByRole("heading", { name: "이용약관", exact: true })).toBeVisible();
    await expect(page.getByText(/beta-terms-v1.*시행일 2026년 12월 18일/)).toBeVisible();
    await expect(page.getByText(/365일/)).toBeVisible();
    await expect(page.getByText(/개인이 운영하는 공개 베타 서비스/)).toBeVisible();
    await expect(page.getByText(/14일 동안 한국 날짜 기준 하루 최대 3회/)).toBeVisible();
    await expect(page.getByRole("link", { name: "sakezuki.contact@gmail.com" })).toHaveAttribute("href", "mailto:sakezuki.contact@gmail.com");
    expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(320);
    await page.getByRole("link", { name: "개인정보 처리방침", exact: true }).click();
    await expect(page.getByRole("heading", { name: "개인정보 처리방침", exact: true })).toBeVisible();
    await expect(page.getByText(/beta-privacy-v1.*시행일 2026년 12월 18일/)).toBeVisible();
    await expect(page.getByText(/365일/)).toBeVisible();
    await expect(page.getByText(/개인이 운영하는 SakeZuki/)).toBeVisible();
    await expect(page.getByText(/개인 기록 삭제만으로/)).toBeVisible();
    await expect(page.getByText(/55일간.*유료 Gemini API.*제품 개선에 사용하지 않습니다/)).toBeVisible();
    await expect(page.getByText(/서비스 로그의 보관 기준은 최대 30일/)).toBeVisible();
    await expect(page.getByText(/정기 백업은 14일.*구조 변경을 위한 백업은 30일/)).toBeVisible();
    await expect(page.getByRole("link", { name: "sakezuki.contact@gmail.com" })).toHaveAttribute("href", "mailto:sakezuki.contact@gmail.com");
    expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(320);
});

test("email signup automatically signs in with ten credits", async ({ page }) => {
    await page.goto("/login");
    await page.getByRole("link", { name: "일반 회원가입" }).click();
    await expect(page).toHaveURL(/\/signup$/);
    const email = page.getByRole("textbox", { name: "이메일", exact: true });
    const address = `e2e-signup-${crypto.randomUUID()}@example.invalid`;
    await email.fill(address);
    await expect(email).toHaveValue(address);
    await page.getByRole("textbox", { name: "이름", exact: true }).fill("브라우저 가입");
    await page.getByLabel("비밀번호", { exact: true }).fill("browser-signup-password");
    await page.getByLabel("비밀번호 확인", { exact: true }).fill("browser-signup-password");
    await expect(page.getByRole("button", { name: "가입 완료" })).toBeDisabled();
    for (const box of await page.getByRole("checkbox").all()) await box.check();
    await expect(email).toHaveValue(address);
    const registration = page.waitForResponse(response => new URL(response.url()).pathname === "/api/auth/signup"
        && response.request().method() === "POST");
    await page.getByRole("button", { name: "가입 완료" }).click();
    expect((await registration).status()).toBe(200);

    await expect(page).toHaveURL(/\/account$/);
    await expect(page.getByText("브라우저 가입", { exact: true })).toBeVisible();
    await expect(page.getByText("잔여 크레딧 10개", { exact: true })).toBeVisible();
});

test("one-click demo login reaches recommendations without showing paid balance", async ({ page }) => {
    await page.goto("/login");
    await expect(page.getByRole("heading", { name: "서비스 체험하기" })).toBeVisible();
    await page.getByRole("button", { name: "체험용 계정으로 시작하기" }).click();
    await expect(page).toHaveURL(/\/recommend$/);
    await expect(page.getByText("무료 체험 계정", { exact: true })).toBeVisible();
    await expect(page.getByText(/잔여 크레딧/)).toHaveCount(0);
});

test("disabled demo policy hides the login control", async ({ page }) => {
    await page.route("**/api/auth/signup-policy", route => route.fulfill({
        json: { socialEnabled: false, emailEnabled: false, demoEnabled: false, termsVersion: "", privacyVersion: "", termsUrl: "", privacyUrl: "" },
    }));
    await page.goto("/login");
    await expect(page.getByRole("button", { name: "이메일로 로그인" })).toBeEnabled();
    await expect(page.getByRole("button", { name: "체험용 계정으로 시작하기" })).toHaveCount(0);
});

function loginControls(page: Page) {
    const email = page.getByRole("textbox", { name: "이메일", exact: true });
    const password = page.getByLabel("비밀번호", { exact: true });
    const button = page.getByRole("button", { name: "이메일로 로그인", exact: true });
    return { email, password, button };
}

function watchCredentialRequests(page: Page) {
    const navigations: { path: string; method: string }[] = [];
    const synthetic = ["autofill@example.invalid", "browser-fixture-password", "wrong-password",
        process.env.AUTH_TEST_LOGIN_EMAIL, process.env.AUTH_TEST_LOGIN_PASSWORD].filter(Boolean) as string[];
    let unexpectedCredentialRequests = 0;
    let loginPosts = 0;
    page.on("request", request => {
        const url = new URL(request.url());
        const method = request.method();
        const navigation = request.isNavigationRequest();
        const loginPost = url.origin === new URL(page.url()).origin && url.pathname === "/api/auth/login" &&
            method === "POST" && !navigation;
        if (navigation) navigations.push({ path: url.pathname, method });
        if (loginPost) loginPosts++;
        const contains = (value: string) => synthetic.some(secret => value.includes(secret) || value.includes(encodeURIComponent(secret)));
        if (contains(url.href) || (!loginPost && contains(request.postData() ?? ""))) unexpectedCredentialRequests++;
    });
    return { navigations, loginPosts: () => loginPosts, unexpected: () => unexpectedCredentialRequests };
}

async function attemptBeforeHydration(page: Page) {
    const { email, password, button } = loginControls(page);
    await expect(button).toBeDisabled();
    await expect(email).toBeDisabled();
    await expect(password).toBeDisabled();
    await expect(email).toHaveAttribute("autocomplete", "username");
    await expect(password).toHaveAttribute("autocomplete", "current-password");
    // Model already-populated credential fields without relying on a Chromium profile or password store.
    await email.evaluate((input: HTMLInputElement) => { input.value = "autofill@example.invalid"; input.focus(); });
    await page.keyboard.press("Enter");
    await password.evaluate((input: HTMLInputElement) => { input.value = "browser-fixture-password"; input.focus(); });
    await page.keyboard.press("Enter");
    const form = page.locator("form");
    await expect(form).toHaveAttribute("method", "post");
    expect(await form.evaluate((node: HTMLFormElement) => [...new FormData(node).keys()])).toEqual([]);
    const bounds = (await button.boundingBox())!;
    await page.mouse.click(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2);
    await expect(page).toHaveURL(/\/login\?returnTo=%2Faccount$/);
}

test.describe("server-rendered login without JavaScript", () => {
    test.use({ javaScriptEnabled: false });
    test("credentials cannot trigger a native GET or POST", async ({ page }) => {
        const requests = watchCredentialRequests(page);
        await page.goto("/login?returnTo=%2Faccount");
        await attemptBeforeHydration(page);
        expect(requests.navigations).toEqual([{ path: "/login", method: "GET" }]);
        expect(requests.loginPosts()).toBe(0);
        expect(requests.unexpected()).toBe(0);
    });
});

test("login waits for hydration and submits once to the login API before returning", async ({ page }) => {
    test.setTimeout(60000);
    test.skip(!process.env.AUTH_TEST_LOGIN_EMAIL || !process.env.AUTH_TEST_LOGIN_PASSWORD, "Requires the isolated E2E server fixtures");
    const requests = watchCredentialRequests(page);
    let releaseScripts!: () => void;
    const scripts = new Promise<void>(resolve => { releaseScripts = resolve; });
    let heldScripts = 0;
    await page.route(url => url.pathname.startsWith("/_next/") && url.pathname.endsWith(".js"), async route => {
        if (route.request().resourceType() === "script") {
            heldScripts++;
            await scripts;
        }
        await route.continue();
    });
    await page.goto("/login?returnTo=%2Faccount", { waitUntil: "commit" });
    const { email, password, button } = loginControls(page);
    let serverEmail;
    try {
        await expect.poll(() => heldScripts).toBeGreaterThan(0);
        await attemptBeforeHydration(page);
        serverEmail = await email.elementHandle();
        expect(requests.navigations).toEqual([{ path: "/login", method: "GET" }]);
        expect(requests.loginPosts()).toBe(0);
    } finally {
        releaseScripts();
    }
    await expect(button).toBeEnabled();
    // Password managers can discover the freshly mounted enabled controls.
    expect(await serverEmail.evaluate(input => input.isConnected)).toBe(false);
    await serverEmail.dispose();
    await email.fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
    await password.fill("wrong-password");
    await password.press("Enter");
    await expect(page.locator("form").getByRole("alert")).toBeVisible();
    await password.fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
    await button.evaluate((node: HTMLButtonElement) => { node.click(); node.click(); });
    await expect(page).toHaveURL(/\/account$/);
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    expect(requests.loginPosts()).toBe(2);
    expect(requests.navigations).toEqual([{ path: "/login", method: "GET" }]);
    expect(requests.unexpected()).toBe(0);
});

test("two tabs serialize refresh and retain the same CSRF session", async ({ page, context }) => {
    test.skip(!process.env.AUTH_TEST_LOGIN_EMAIL || !process.env.AUTH_TEST_LOGIN_PASSWORD, "Requires the isolated E2E server fixtures");
    const login = await csrfPost(context.request, "/api/auth/login", {
        email: process.env.AUTH_TEST_LOGIN_EMAIL, password: process.env.AUTH_TEST_LOGIN_PASSWORD,
    });
    expect(login.status()).toBe(200);
    const csrfResponse = await context.request.get("/api/auth/csrf");
    expect(csrfResponse.status()).toBe(200);
    const previousCsrf = await csrfResponse.json();
    const sessionCookie = async () => (await context.cookies()).find(c => c.name === "JSESSIONID")?.value;
    const previousSession = await sessionCookie();
    expect(Boolean(previousSession)).toBe(true);

    let releaseRefresh!: () => void;
    const firstMayFinish = new Promise<void>(resolve => { releaseRefresh = resolve; });
    await page.route("**/api/auth/refresh", async route => { await firstMayFinish; await route.continue(); });
    const firstSent = page.waitForRequest("**/api/auth/refresh");
    const firstResponse = page.waitForResponse("**/api/auth/refresh");
    const second = await context.newPage();
    const secondResponse = second.waitForResponse("**/api/auth/refresh");
    try {
        await page.goto("/account");
        await firstSent;
        await second.goto("/account");
        await expect.poll(() => second.evaluate(async () => {
            const locks = await navigator.locks.query();
            return locks.pending?.some(lock => lock.name === "sakezuki-auth");
        })).toBe(true);
    } finally {
        releaseRefresh();
    }
    expect((await firstResponse).status()).toBe(200);
    expect((await secondResponse).status()).toBe(200);
    for (const tab of [page, second]) {
        await expect(tab.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    }
    expect(await sessionCookie() === previousSession).toBe(true);
    const queued = await context.request.post("/api/auth/refresh", {
        headers: { [previousCsrf.headerName]: previousCsrf.token }, data: {},
    });
    expect(queued.status()).toBe(200);
    const logout = page.waitForResponse("**/api/auth/logout");
    await page.getByRole("button", { name: "로그아웃", exact: true }).click();
    expect((await logout).status()).toBe(204);
    await expect(second).toHaveURL(/\/login\?returnTo=/);
});

test("logout without a server reply closes private UI and allows another login", async ({ page, context }) => {
    test.skip(!process.env.AUTH_TEST_SECOND_EMAIL || !process.env.AUTH_TEST_SECOND_PASSWORD ||
        !process.env.AUTH_TEST_LOGIN_EMAIL || !process.env.AUTH_TEST_LOGIN_PASSWORD, "Requires the isolated E2E server fixtures");
    expect((await csrfPost(context.request, "/api/auth/login", {
        email: process.env.AUTH_TEST_LOGIN_EMAIL, password: process.env.AUTH_TEST_LOGIN_PASSWORD,
    })).status()).toBe(200);
    await page.goto("/account");
    await page.route("**/api/auth/logout", route => route.abort("failed"), { times: 1 });
    await page.getByRole("button", { name: "로그아웃", exact: true }).click();
    await expect(page).toHaveURL(/\/login\?returnTo=/);
    await expect(page.getByText("로그아웃을 완료하지 못했습니다.", { exact: false })).toBeVisible();
    await expect(page.getByRole("heading", { name: "마이페이지", exact: true })).toHaveCount(0);
    await page.reload();
    await expect(page.getByRole("textbox", { name: "이메일", exact: true })).toBeVisible();
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toHaveCount(0);
    await expect(page.getByText("로그아웃을 완료하지 못했습니다.", { exact: false })).toBeVisible();

    await page.getByRole("textbox", { name: "이메일", exact: true }).fill(process.env.AUTH_TEST_SECOND_EMAIL!);
    await page.getByLabel("비밀번호", { exact: true }).fill(process.env.AUTH_TEST_SECOND_PASSWORD!);
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page).toHaveURL(/\/account$/);
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    await expect(page.getByText("로그아웃을 완료하지 못했습니다.", { exact: false })).toHaveCount(0);
    const refreshed = await csrfPost(context.request, "/api/auth/refresh");
    expect(refreshed.status()).toBe(200);
    const profile = await context.request.get("/api/user/me", {
        headers: { Authorization: `Bearer ${(await refreshed.json()).accessToken}` },
    });
    expect(profile.status()).toBe(200);
    expect((await profile.json()).email === process.env.AUTH_TEST_SECOND_EMAIL).toBe(true);
});

test("email login, reload restoration, rotation, 403 and logout in Chromium", async ({ page, context }) => {
    test.setTimeout(110000);
    test.skip(!process.env.AUTH_TEST_LOGIN_EMAIL || !process.env.AUTH_TEST_LOGIN_PASSWORD, "Requires the isolated E2E server fixtures");
    await page.goto("/account"); await expect(page).toHaveURL(/\/login\?returnTo=/);
    await page.getByRole("textbox", { name: "이메일", exact: true }).fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
    await page.getByLabel("비밀번호", { exact: true }).fill("wrong-password");
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page.getByRole("alert")).toBeVisible();
    await page.getByLabel("비밀번호", { exact: true }).fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page).toHaveURL(/\/account$/);
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    const old = (await context.cookies()).find(c => c.name === "sakezuki_refresh")!;
    expect(old.httpOnly).toBe(true); expect(old.path).toBe("/api/auth"); expect(old.sameSite).toBe("Lax");
    await page.reload();
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    const rotated = (await context.cookies()).find(c => c.name === "sakezuki_refresh")!;
    expect(old.value !== rotated.value).toBe(true);
    const tokens = await csrfPost(context.request, "/api/auth/refresh"); expect(tokens.status()).toBe(200);
    const token = (await tokens.json()).accessToken;
    expect((await context.request.get("/api/admin/e2e-probe", { headers: { Authorization: `Bearer ${token}` } })).status()).toBe(403);
    // The E2E server issues 2-second tokens. Wait for real expiration plus the default 60-second clock tolerance.
    await expect.poll(async () => (await context.request.get("/api/user/me", {
        headers: { Authorization: `Bearer ${token}` },
    })).status(), { timeout: 75000, intervals: [1000, 2000] }).toBe(401);
    let refreshes = 0;
    page.on("request", request => { if (new URL(request.url()).pathname === "/api/auth/refresh" && request.method() === "POST") refreshes++; });
    await page.getByRole("link", { name: "사케 목록", exact: true }).click();
    await expect(page.getByRole("heading", { name: "사케 목록", exact: true })).toBeVisible();
    await expect.poll(() => refreshes).toBe(1);
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    await page.getByRole("link", { name: "마이페이지", exact: true }).click();
    await expect(page.getByRole("heading", { name: "마이페이지", exact: true })).toBeVisible();
    const serverLogout = page.waitForResponse(response => response.url().endsWith("/api/auth/logout") && response.request().method()==="POST");
    await page.getByRole("button", { name: "로그아웃", exact: true }).click();
    expect((await serverLogout).ok()).toBe(true);
    await expect(page).toHaveURL(/\/login\?returnTo=/);
    expect((await csrfPost(context.request, "/api/auth/refresh")).status()).toBe(401);
});


for (const width of [320, 1440]) {
    test(`closed signup leaves both sign-in methods available at ${width}px`, async ({ page }) => {
        await page.setViewportSize({ width, height: 800 });
        await page.route("**/api/auth/signup-policy", route => route.fulfill({ json: {
            emailEnabled: false, socialEnabled: false, demoEnabled: false, initialCreditOnSignup: false,
            termsVersion: "", privacyVersion: "", termsUrl: "", privacyUrl: "",
        } }));
        await page.goto("/login?error=signup-closed");
        await expect(page.getByRole("main").getByRole("alert")).toContainText("기존 이메일 및 Google 계정은 로그인할 수 있습니다.");
        await expect(page.getByRole("button", { name: "이메일로 로그인" })).toBeEnabled();
        const google = page.getByRole("button", { name: "Google로 계속하기" });
        await expect(google).toBeEnabled();
        await expect(page.getByRole("link", { name: "일반 회원가입" })).toHaveCount(0);
        await page.getByLabel("비밀번호", { exact: true }).focus();
        await page.keyboard.press("Tab");
        await expect(page.getByRole("button", { name: "이메일로 로그인" })).toBeFocused();
        await page.keyboard.press("Tab");
        await expect(google).toBeFocused();
        expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(width);

        await page.goto("/signup");
        await expect(page.getByRole("main").getByRole("alert")).toContainText("현재 이메일 신규 가입을 받지 않습니다.");
        await expect(page.getByRole("button", { name: "가입 완료" })).toHaveCount(0);
        await page.getByRole("link", { name: "로그인으로 돌아가기" }).click();
        await expect(page).toHaveURL(/\/login$/);
    });
}
