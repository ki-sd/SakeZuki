import { expect, test } from "@playwright/test";
import type { Onboarding, VerificationAttempt } from "../../app/api/onboarding";

for (const width of [320, 390, 768, 1440]) {
    test(`Turnstile resumes uncertain verification and payment at ${width}px`, async ({ page }, info) => {
        await page.setViewportSize({ width, height: 850 });
        let progress: Onboarding = {
            stage: "VERIFICATION_PENDING", version: 4, suggestedName: "회원", displayName: "사케の기록",
            taste: "DRY", purpose: "EXPLORING", personalization: false, experience: null,
        };
        let attempt: VerificationAttempt | null = null;
        const id = "f6b3c480-9d33-4b04-9b40-fc20c3a961da";
        const token = "synthetic-widget-response";
        let scriptCalls = 0;
        let submitCalls = 0;
        let payCalls = 0;
        await page.route("**/api/auth/csrf", route => route.fulfill({ json: { token: "fixture", headerName: "X-CSRF-TOKEN" } }));
        await page.route("**/api/auth/refresh", route => route.fulfill({ json: { accessToken: "fixture" } }));
        await page.route("**/api/user/me", route => route.fulfill({ json: {
            memberNo: 41, email: null, roles: ["ROLE_USER"], onboardingRequired: progress.stage !== "COMPLETE",
        } }));
        await page.route("https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit", route => {
            if (++scriptCalls === 1) return route.abort();
            return route.fulfill({
                contentType: "application/javascript",
                body: `window.turnstile = {
                    render(element, options) {
                        if (options.cData !== "${id}" || options.action !== "onboarding_grant") throw Error("binding");
                        const button = document.createElement("button");
                        button.type = "button";
                        button.textContent = "모의 보안 확인";
                        button.onclick = () => options.callback("${token}");
                        element.replaceChildren(button);
                        return "fixture";
                    },
                    remove() { document.querySelector("[aria-label='Cloudflare 보안 확인']")?.replaceChildren(); }
                };`,
            });
        });
        await page.route("**/api/user/onboarding**", route => {
            const path = new URL(route.request().url()).pathname;
            if (path.endsWith("/policy")) return route.fulfill({ json: {
                enabled: true, grantEnabled: true, siteKey: "fixture-key", action: "onboarding_grant",
            } });
            if (path.endsWith("/verification")) {
                if (route.request().method() === "POST") {
                    expect(route.request().postDataJSON().version).toBe(4);
                    attempt = { id, state: "ISSUED", expiresAt: Math.floor(Date.now() / 1000) + 180,
                        retryAt: null, retrySameToken: false };
                }
                return attempt ? route.fulfill({ json: attempt }) : route.fulfill({ status: 204 });
            }
            if (path.endsWith("/submit")) {
                expect(path).toContain(id);
                expect(route.request().postDataJSON()).toEqual({ version: 4, token });
                if (++submitCalls === 1) return route.fulfill({ status: 429, headers: { "Retry-After": "1" } });
                attempt = { ...attempt!, state: "VERIFIED" };
                return route.abort();
            }
            if (path.endsWith("/complete")) {
                expect(route.request().postDataJSON()).toEqual({ version: 4, attemptId: id });
                payCalls++;
                progress = { ...progress, stage: "COMPLETE", version: 5 };
                return route.abort();
            }
            return route.fulfill({ json: progress });
        });

        await page.goto("/onboarding");
        await page.getByRole("button", { name: "보안 검증 시작" }).click();
        await expect(page.getByRole("main").getByRole("alert")).toContainText("불러오지 못했습니다");
        await page.getByRole("button", { name: "보안 확인 다시 불러오기" }).click();
        const widget = page.getByRole("button", { name: "모의 보안 확인" });
        await widget.focus();
        await expect(widget).toBeFocused();
        await page.keyboard.press("Enter");
        const submit = page.getByRole("button", { name: "검증 제출", exact: true });
        await submit.click();
        await expect(page.getByRole("main").getByRole("alert")).toContainText("요청이 많습니다");
        await submit.click();
        const pay = page.getByRole("button", { name: "최초 크레딧 받기" });
        await expect(pay).toBeVisible();
        await page.reload();
        await expect(pay).toBeVisible();
        await expect(widget).toHaveCount(0);
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
        expect(await page.evaluate(() => JSON.stringify(localStorage) + JSON.stringify(sessionStorage))).not.toContain(token);
        await page.screenshot({ path: info.outputPath(`turnstile-verified-${width}.png`) });
        await pay.click();
        await expect(page).toHaveURL(/\/account$/);
        expect(payCalls).toBe(1);
    });
}
