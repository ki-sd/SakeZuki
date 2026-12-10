import { randomUUID } from "node:crypto";
import { expect, test, type APIRequestContext } from "@playwright/test";

async function csrf(request: APIRequestContext) {
    const response = await request.get("/api/auth/csrf");
    expect(response.status()).toBe(200);
    const token = await response.json();
    return { [token.headerName]: token.token };
}

async function login(request: APIRequestContext, email: string, password: string) {
    const response = await request.post("/api/auth/login", { headers: await csrf(request), data: { email, password } });
    expect(response.status()).toBe(200);
    return { Authorization: `Bearer ${(await response.json()).accessToken}` };
}

async function signup(request: APIRequestContext) {
    const email = `${randomUUID()}@example.invalid`;
    const password = randomUUID();
    const response = await request.post("/api/auth/signup", {
        headers: await csrf(request),
        data: { email, password, passwordConfirmation: password, name: "세션 검증", termsAccepted: true,
            privacyAccepted: true, termsVersion: "browser-terms", privacyVersion: "browser-privacy" },
    });
    expect(response.status()).toBe(200);
    return { email, password, auth: { Authorization: `Bearer ${(await response.json()).accessToken}` } };
}

test("session management isolates owners and signs out a device and the current session", async ({ browser, context, page }, info) => {
    test.setTimeout(60000);
    test.skip(!process.env.AUTH_TEST_BASE_URL, "Requires the isolated E2E server");
    const settings = { baseURL: info.project.use.baseURL };
    const device = await browser.newContext({ ...settings, userAgent: "Mozilla/5.0 (Linux; Android 14) Chrome/130.0 Mobile" });
    const outsider = await browser.newContext(settings);
    try {
        const { email, password, auth: owner } = await signup(context.request);
        const otherDevice = await login(device.request, email, password);
        const { auth: otherOwner } = await signup(outsider.request);
        const root = "/api/auth/sessions";
        const foreign = await outsider.request.get(root, { headers: otherOwner });
        expect(foreign.status()).toBe(200);
        const foreignId = (await foreign.json()).current.id;
        expect((await context.request.get(root, { headers: otherOwner })).status()).toBe(401);
        expect((await context.request.delete(`${root}/${foreignId}`, { headers: { ...owner, ...await csrf(context.request) } })).status()).toBe(404);

        await page.setViewportSize({ width: 390, height: 820 });
        await page.goto("/account");
        await page.getByText("로그인 및 보안", { exact: true }).click();
        const sessions = page.getByRole("region", { name: "로그인된 세션" });
        await expect(sessions.getByRole("heading", { name: "현재 로그인 세션" })).toBeVisible();
        const remove = sessions.getByRole("button", { name: "Chrome · Android 세션 로그아웃" });
        await expect(remove).toBeVisible();
        for (const width of [320, 390, 768, 1440]) {
            await page.setViewportSize({ width, height: 820 });
            expect(await sessions.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true);
            if (width === 390 || width === 1440) await sessions.screenshot({ path: info.outputPath(`login-sessions-${width}.png`) });
        }
        await page.setViewportSize({ width: 390, height: 820 });
        await remove.focus();
        await page.keyboard.press("Enter");
        const dialog = page.getByRole("dialog", { name: "선택한 세션 로그아웃" });
        await expect(dialog).toBeVisible();
        await page.keyboard.press("Escape");
        await expect(remove).toBeFocused();
        await remove.click();
        await dialog.getByRole("button", { name: "로그아웃 확인" }).click();
        await expect(sessions.getByText("다른 로그인 세션이 없습니다.")).toBeVisible();
        expect((await device.request.get("/api/user/me", { headers: otherDevice })).status()).toBe(401);
        expect((await device.request.post("/api/auth/refresh", { headers: await csrf(device.request), data: {} })).status()).toBe(401);
        expect((await outsider.request.get("/api/user/me", { headers: otherOwner })).status()).toBe(200);

        await sessions.getByRole("button", { name: "모든 세션 로그아웃", exact: true }).click();
        await page.getByRole("dialog", { name: "모든 세션 로그아웃" }).getByRole("button", { name: "로그아웃 확인" }).click();
        await expect(page).toHaveURL(/\/login\?returnTo=/);
        await expect(page.getByText("현재 로그인 세션이 종료됐습니다.", { exact: false })).toBeVisible();
        expect((await context.request.get("/api/user/me", { headers: owner })).status()).toBe(401);
    } finally {
        await device.close();
        await outsider.close();
    }
});
