import { expect, test } from "@playwright/test";
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import type { Onboarding } from "../../app/api/onboarding";
import type { PublicExample } from "../../types/pairing";

const examples: PublicExample[] = JSON.parse(readFileSync(
    resolve(__dirname, "../../../backend/src/main/resources/examples/recommendations.json"), "utf8",
));

for (const width of [320, 390, 768, 1440]) {
    test(`onboarding preserves edits and resumes from the server at ${width}px`, async ({ page }) => {
        await page.setViewportSize({ width, height: 900 });
        let state: Onboarding = {
            stage: "PROFILE", version: 0, suggestedName: "회원", displayName: null,
            taste: null, purpose: null, personalization: false, experience: null,
        };
        let first = true;
        await page.route("**/api/auth/csrf", route => route.fulfill({ json: { token: "fixture", headerName: "X-CSRF-TOKEN" } }));
        await page.route("**/api/auth/refresh", route => route.fulfill({ json: { accessToken: "fixture" } }));
        await page.route("**/api/user/me", route => route.fulfill({ json: { memberNo: 41, email: null, roles: ["ROLE_USER"], onboardingRequired: true } }));
        await page.route("**/api/examples/recommendations", route => route.fulfill({ json: examples }));
        await page.route("**/api/user/onboarding**", route => {
            const path = new URL(route.request().url()).pathname;
            if (path.endsWith("/verification/policy")) return route.fulfill({ json: { enabled: false, grantEnabled: false } });
            if (route.request().method() === "GET") return route.fulfill({ json: state });
            const data = route.request().postDataJSON();
            if (path.endsWith("/profile")) {
                if (first) {
                    first = false;
                    return route.fulfill({ status: 409, body: "다른 화면에서 변경됐습니다." });
                }
                state = { ...state, stage: "PREFERENCES", displayName: data.displayName, version: state.version + 1 };
            } else if (path.endsWith("/preferences")) {
                state = { ...state, stage: "EXPERIENCE", taste: data.taste, purpose: data.purpose, personalization: data.personalization, version: state.version + 1 };
            } else if (path.endsWith("/confirm")) {
                expect(data.experienceId).toBe("fixture-experience");
                expect(data.exampleVersion).toBe("fixture-version");
                state = { ...state, stage: "VERIFICATION_PENDING", experience: null, version: state.version + 1 };
            } else {
                const example = examples.find(candidate => candidate.slug === data.exampleSlug);
                if (!example) throw new Error("Approved example missing");
                state = { ...state, experience: { id: "fixture-experience", version: "fixture-version", example }, version: state.version + 1 };
            }
            return route.fulfill({ json: state });
        });
        await page.goto("/onboarding");
        const name = page.getByRole("textbox", { name: "표시 이름" });
        await name.fill("사케の기록");
        await page.keyboard.press("Tab");
        const save = page.getByRole("button", { name: "저장하고 계속" });
        await expect(save).toBeFocused();
        expect(await save.evaluate(button => button.matches(":focus-visible"))).toBe(true);
        await page.keyboard.press("Enter");
        await expect(page.getByRole("main").getByRole("alert")).toContainText("다른 화면");
        await page.getByRole("button", { name: "최신 진행 불러오기" }).click();
        await expect(name).toHaveValue("사케の기록");
        await save.click();
        await page.getByLabel("좋아하는 맛").selectOption("NONE");
        await page.getByLabel("주로 이용하려는 목적").selectOption("UNSURE");
        await expect(page.getByRole("checkbox", { name: "추후 개인화 추천에 이 설정 사용" })).not.toBeChecked();
        await save.click();
        await page.getByRole("button", { name: "음식 → 사케" }).click();
        await expect(page.getByText(examples.find(example => example.kind === "SAKE")!.title, { exact: true })).toBeVisible();
        await page.getByRole("button", { name: "사케 → 음식" }).click();
        await page.reload();
        await expect(page.getByRole("button", { name: "사케 → 음식" })).toHaveAttribute("aria-pressed", "true");
        await page.getByRole("button", { name: "예시를 확인하고 계속" }).click();
        await expect(page.getByRole("heading", { name: "최종 검증 대기" })).toBeVisible();
        await expect(page.getByText(/현재 잔액은 0크레딧/)).toBeVisible();
        expect(await page.locator("body").evaluate(body => body.scrollWidth)).toBeLessThanOrEqual(width);
    });
}
