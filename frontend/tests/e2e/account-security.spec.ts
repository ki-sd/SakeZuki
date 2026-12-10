import { expect, test } from "@playwright/test";
import type { AccountSecurity, Intent } from "../../app/api/accountSecurity";

for (const width of [320, 390, 768, 1440]) {
    test(`account security restores and confirms a link at ${width}px`, async ({ page }, info) => {
        await page.setViewportSize({ width, height: 900 });
        let intent: Intent | undefined;
        let rejected = false;
        let confirmations = 0;
        const id = "8c206ddd-45f2-48e3-a4f8-b58489967418";
        const summary: AccountSecurity = {
            enabled: true, password: true, googleReauthentication: true, intents: [],
            methods: [
                { provider: "GOOGLE", connected: 0, available: true, unlinkAllowed: false },
                { provider: "NAVER", connected: 1, available: true, unlinkAllowed: false },
            ],
        };
        await page.route("**/api/auth/csrf", route => route.fulfill({ json: { token: "fixture", headerName: "X-CSRF-TOKEN" } }));
        await page.route("**/api/auth/refresh", route => route.fulfill({ json: { accessToken: "fixture" } }));
        await page.route("**/api/user/me", route => route.fulfill({ json: { memberNo: 7, roles: ["ROLE_USER"], email: null } }));
        await page.route("**/api/user/account", route => route.fulfill({ json: { name: "試験 회원", balance: 10 } }));
        await page.route("**/api/user/credits/ledger*", route => route.fulfill({ json: [] }));
        await page.route("**/api/user/recommendations*", route => route.fulfill({ json: [] }));
        await page.route("**/api/user/onboarding", route => route.fulfill({ json: { stage: "OPTIONAL", version: 0 } }));
        await page.route("**/api/auth/sessions", route => route.fulfill({ json: {
            current: { id, loginMethod: "PASSWORD", browser: "CHROME", operatingSystem: "LINUX",
                createdAt: 1_700_000_000, lastRefreshAt: 1_700_000_005, expiresAt: 1_702_592_000 },
            others: [],
        } }));
        await page.route("**/api/auth/account-security**", route => {
            const path = new URL(route.request().url()).pathname;
            if (path.endsWith("/intents")) {
                expect(route.request().postDataJSON()).toEqual({ operation: "LINK", provider: "GOOGLE" });
                intent = { id, stage: "REAUTH_REQUIRED", provider: "GOOGLE", operation: "LINK", expiresAt: 9999999999 };
                return route.fulfill({ json: intent });
            }
            if (path.endsWith("/password")) {
                expect(route.request().headers()["x-csrf-token"]).toBe("fixture");
                if (!rejected) {
                    rejected = true;
                    return route.fulfill({ status: 403, body: "비밀번호를 확인해 주세요." });
                }
                intent = { ...intent!, stage: "PROVED" };
                return route.fulfill({ json: intent });
            }
            if (path.endsWith("/oauth")) {
                expect(route.request().postDataJSON()).toEqual({ reauth: false, provider: "GOOGLE" });
                return route.fulfill({ json: { path: "/api/auth/account-security/oauth/start/" + id } });
            }
            if (path.endsWith("/start/" + id)) {
                intent = { ...intent!, stage: "CONFIRM" };
                return route.fulfill({ status: 302, headers: { Location: "/account#login-security" } });
            }
            if (path.endsWith("/confirm")) {
                expect(route.request().postDataJSON()).toEqual({ consent: true });
                confirmations++;
                intent = { ...intent!, stage: "DONE" };
                summary.methods[0].connected = 1;
                summary.methods[0].unlinkAllowed = true;
                return route.abort();
            }
            return route.fulfill({ json: { ...summary, intents: intent ? [intent] : [] } });
        });

        await page.goto("/account");
        await page.getByText("로그인 및 보안", { exact: true }).click();
        await expect(page.getByText("사용 가능", { exact: true })).toBeVisible();
        await page.getByRole("button", { name: "Google 연결", exact: true }).click();
        const pass = page.getByLabel("현재 비밀번호");
        await pass.fill("wrong");
        await pass.press("Enter");
        await expect(page.getByRole("main").getByRole("alert")).toContainText("비밀번호를 확인해 주세요");
        await expect(pass).toHaveValue("");
        await pass.fill("isolated-credential");
        await pass.press("Enter");
        await page.getByRole("button", { name: "연결할 Google 인증" }).click();
        await expect(page).toHaveURL(/#login-security$/);
        const open = page.getByRole("button", { name: "Google 연결 확인" });
        await open.click();
        const dialog = page.getByRole("dialog", { name: "Google 연결 확인" });
        await expect(dialog.getByRole("button", { name: "돌아가기" })).toBeFocused();
        await page.keyboard.press("Escape");
        await expect(open).toBeFocused();
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
        await open.click();
        await page.screenshot({ path: info.outputPath(`account-security-${width}.png`) });
        await dialog.getByRole("button", { name: "Google 연결 확정" }).click();
        await expect(page.getByRole("button", { name: "Google 해제" })).toBeVisible();
        await expect(page.getByText("저장된 변경을 확인했습니다.")).toBeVisible();
        expect(confirmations).toBe(1);
    });
}
