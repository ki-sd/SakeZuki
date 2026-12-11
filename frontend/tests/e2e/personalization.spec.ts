import { expect, test } from "@playwright/test";
import type { Onboarding } from "../../app/api/onboarding";

for (const width of [390, 1440]) {
    test(`optional taste settings and personalized recommendation at ${width}px`, async ({ page }, testInfo) => {
        await page.setViewportSize({ width, height: 900 });
        let profile: Onboarding = {
            stage: "OPTIONAL", version: 0, suggestedName: "기존 회원", displayName: null, taste: null,
            purpose: null, personalization: false, experience: null,
        };
        let saves = 0;
        let recommendations = 0;
        await page.route("**/api/auth/csrf", route => route.fulfill({ json: { token: "fixture", headerName: "X-CSRF-TOKEN" } }));
        await page.route("**/api/auth/refresh", route => route.fulfill({ json: { accessToken: "fixture" } }));
        await page.route("**/api/user/me", route => route.fulfill({ json: { memberNo: 41, roles: ["ROLE_USER"], onboardingRequired: false } }));
        await page.route("**/api/user/account", route => route.fulfill({ json: { name: "기존 회원", verified: true, balance: 9, historyDays: 30 } }));
        await page.route("**/api/auth/account-security", route => route.fulfill({ json: { enabled: false, methods: [], intents: [] } }));
        await page.route("**/api/auth/sessions", route => route.fulfill({ json: { sessions: [] } }));
        await page.route("**/api/user/recommendations?*", route => route.fulfill({ json: [] }));
        await page.route("**/api/user/credits/ledger?*", route => route.fulfill({ json: [] }));
        await page.route("**/api/user/onboarding**", route => {
            if (route.request().method() === "GET") return route.fulfill({ json: profile });
            expect(new URL(route.request().url()).pathname).toBe("/api/user/onboarding/preferences");
            expect(route.request().method()).toBe("PUT");
            const update = route.request().postDataJSON();
            expect(update).toEqual({ version: 0, taste: "SWEET", purpose: "EXPLORING", personalization: true });
            if (++saves === 1) return route.fulfill({ status: 409, json: { message: "설정이 바뀌었습니다." } });
            profile = { ...profile, ...update, version: 1 };
            return route.fulfill({ json: profile });
        });
        await page.route("**/api/user/recommendations/match", route => route.fulfill({ json: { match: null } }));
        await page.route("**/api/recommend/sake", route => {
            recommendations++;
            return route.fulfill({ json: {
                food: "간장 닭구이", personalized: profile.personalization,
                recommendations: [1, 3, 2].map(no => ({ no, nameJa: `試験酒 ${no}`, nameKo: `테스트 사케 ${no}`, reason: "간장 양념과 잘 어울립니다." })),
            } });
        });
        await page.goto("/account");
        await page.getByRole("link", { name: "프로필과 취향 수정" }).click();
        await page.getByRole("button", { name: "취향 수정" }).click();
        await expect(page.getByRole("heading", { name: "취향과 이용 목적" })).toBeFocused();
        await page.getByLabel("좋아하는 맛").selectOption("SWEET");
        await page.getByLabel("주로 이용하려는 목적").selectOption("EXPLORING");
        await page.getByRole("checkbox", { name: "개인화 추천에 이 취향 사용" }).check();
        const save = page.getByRole("button", { name: "저장", exact: true });
        await save.click();
        await expect(page.getByRole("main").getByRole("alert")).toContainText("설정이 바뀌었습니다.");
        await expect(page.getByLabel("좋아하는 맛")).toHaveValue("SWEET");
        await save.focus();
        await page.keyboard.press("Enter");
        await expect(page.getByText("저장했습니다.", { exact: true })).toBeVisible();
        expect(recommendations).toBe(0);
        expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(width);
        await page.screenshot({ path: testInfo.outputPath("taste-settings.png"), fullPage: true });

        await page.getByRole("main").getByRole("link", { name: "마이페이지" }).click();
        await expect(page.getByText("개인화 추천에 취향 사용 동의")).toBeVisible();
        await expect(page.getByRole("link", { name: "새로운 사케 둘러보기" })).toBeVisible();
        await page.goto("/recommend?food=" + encodeURIComponent("간장 닭구이"));
        await page.getByRole("button", { name: "추천받기", exact: true }).click();
        const result = page.getByRole("region", { name: "추천 결과" });
        await expect(result.getByText("추천 순서에 저장한 맛 취향을 반영했어요.")).toBeVisible();
        await expect(result.getByRole("heading", { level: 3 })).toHaveText(["테스트 사케 1", "테스트 사케 3", "테스트 사케 2"]);
        expect(recommendations).toBe(1);
        expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(width);
        await result.screenshot({ path: testInfo.outputPath("personalized-result.png") });
    });
}
