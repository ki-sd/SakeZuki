import { expect, test, type Page, type TestInfo } from "@playwright/test";
import sharp from "sharp";
import type { AdminMember } from "../../app/api/adminMembers";
import type { LoginSession } from "../../app/api/loginSessions";

const id = "8c206ddd-45f2-48e3-a4f8-b58489967418";
const receipt = "x".repeat(43);

async function captureAdmin(page: Page, info: TestInfo, name: string, fullPage = false) {
    const viewport = page.viewportSize();
    for (const width of [1440, 768, 390]) {
        await page.setViewportSize({ width, height: 900 });
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
        await page.screenshot({ path: info.outputPath(`${name}-${width}.png`), fullPage });
    }
    if (viewport) await page.setViewportSize(viewport);
}


async function session(page: Page, options = { admin: false, enabled: true }) {
    let refreshes = 0;
    await page.route("**/api/admin/sakes/image-capability", route => route.fulfill({ json: false }));
    await page.route("**/api/admin/sakes/*/image", route => route.fulfill({
        json: { enabled: false, removalEnabled: false, version: "fixture", imageUrl: null, pending: null },
    }));
    await page.route("**/api/auth/csrf", route => route.fulfill({ json: { token: "fixture-csrf", headerName: "X-CSRF-TOKEN" } }));
    await page.route("**/api/auth/refresh", route => {
        refreshes++;
        return route.fulfill({ json: { accessToken: "fixture" } });
    });
    await page.route("**/api/user/me", route => route.fulfill({ json: { memberNo: 7, email: null, roles: options.admin ? ["ROLE_ADMIN"] : ["ROLE_USER"] } }));
    await page.route("**/api/auth/member-features", route => route.fulfill({ json: { withdrawal: options.enabled, adminMembers: options.enabled } }));
    await page.route("**/api/admin/sake-submissions/material-policy", route => route.fulfill({ json: { enabled: false, policyVersion: null, terms: null } }));
    await page.route("**/api/user/account", route => route.fulfill({ json: { name: "검증 회원", balance: 10 } }));
    await page.route("**/api/user/credits/ledger*", route => route.fulfill({ json: [] }));
    await page.route("**/api/user/recommendations*", route => route.fulfill({ json: [] }));
    await page.route("**/api/user/onboarding", route => route.fulfill({ json: { stage: "OPTIONAL", version: 0 } }));
    const now = Math.floor(Date.now() / 1000);
    const current: LoginSession = { id, loginMethod: "PASSWORD", browser: "CHROME", operatingSystem: "LINUX",
        createdAt: now, lastRefreshAt: now, expiresAt: now + 3600 };
    await page.route("**/api/auth/sessions", route => route.fulfill({ json: { current, others: [] } }));
    return { refreshCount: () => refreshes };
}

async function withdrawal(page: Page, google = false) {
    await page.route("**/api/auth/account-security", route => route.fulfill({ json: {
        enabled: false, password: !google, googleReauthentication: google, intents: [],
        methods: [{ provider: google ? "GOOGLE" : "NAVER", connected: 1 }],
    } }));
    await page.route("**/api/auth/account-security/withdrawal", route => route.fulfill({ json: {
        id, receipt, expiresAt: Math.floor(Date.now() / 1000) + 600,
    } }));
}

test("disabled policy hides member menus and normal members cannot access admin", async ({ page }) => {
    await session(page, { admin: false, enabled: false });
    await page.goto("/account");
    await expect(page.getByText("검증 회원")).toBeVisible();
    await expect(page.getByRole("link", { name: "회원 탈퇴" })).toHaveCount(0);
    await page.goto("/account/withdrawal");
    await expect(page.getByText("현재 회원 탈퇴 기능을 이용할 수 없습니다.")).toBeVisible();
    await page.goto("/admin/members");
    await expect(page.getByRole("main").getByRole("alert")).toContainText("관리자 권한이 필요합니다.");
});

for (const result of ["confirmed", "receipt", "unknown"] as const) {
    test(`password withdrawal ${result} at ${result === "receipt" ? 390 : 1440}px`, async ({ page }, info) => {
        const width = result === "receipt" ? 390 : 1440;
        await page.setViewportSize({ width, height: 900 });
        const auth = await session(page);
        await withdrawal(page);
        let confirms = 0;
        let checks = 0;
        await page.route("**/api/auth/account-security/intents/*/password", route => route.fulfill({ json: { stage: "PROVED" } }));
        await page.route("**/api/auth/account-security/withdrawal/*/confirm", async route => {
            expect(route.request().postDataJSON()).toEqual({ consent: true });
            confirms++;
            if (result === "confirmed") return route.fulfill({ json: { accepted: true } });
            return route.abort();
        });
        await page.route("**/api/auth/account-security/withdrawal/receipt", route => {
            expect(route.request().headers().authorization).toBeUndefined();
            expect(route.request().headers()["x-csrf-token"]).toBe("fixture-csrf");
            expect(route.request().postDataJSON()).toEqual({ receipt });
            checks++;
            return route.fulfill({ json: { accepted: result === "receipt" } });
        });

        await page.goto("/account");
        await page.getByRole("link", { name: "회원 탈퇴" }).click();
        await page.getByRole("button", { name: "탈퇴 재인증 시작" }).click();
        await page.getByLabel("현재 비밀번호").fill("synthetic-password");
        await page.getByRole("button", { name: "비밀번호로 재인증" }).click();
        await page.getByRole("button", { name: "탈퇴 최종 확인" }).click();
        const dialog = page.getByRole("dialog");
        await expect(dialog.getByRole("button", { name: "돌아가기" })).toBeFocused();
        const confirm = dialog.getByRole("button", { name: "회원 탈퇴 확정" });
        await expect(confirm).toBeDisabled();
        await dialog.getByRole("checkbox").check();
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
        await page.screenshot({ path: info.outputPath(`withdrawal-${width}.png`) });
        await confirm.evaluate((button: HTMLButtonElement) => { button.click(); button.click(); });
        await expect(page.getByRole("heading", { name: result === "unknown" ? "탈퇴 접수 여부를 확인할 수 없습니다" : "회원 탈퇴를 접수했습니다" })).toBeVisible();
        expect(confirms).toBe(1);
        expect(auth.refreshCount()).toBe(1);
        if (result === "unknown") {
            await page.getByRole("button", { name: "접수 여부 다시 확인" }).click();
            await expect.poll(() => checks).toBe(2);
        }
        if (result !== "unknown") {
            await expect(page.getByRole("link", { name: "로그인", exact: true })).toBeVisible();
        }
        expect(await page.evaluate(() => JSON.stringify(localStorage) + JSON.stringify(sessionStorage))).not.toContain(receipt);
    });
}

test("Google return resumes the server proof and erases temporary data", async ({ page }) => {
    await session(page);
    await withdrawal(page, true);
    await page.route("**/api/auth/account-security/intents/*/oauth", route => route.fulfill({ json: {
        path: "/api/auth/account-security/oauth/start/" + id,
    } }));
    await page.route("**/api/auth/account-security/oauth/start/*", route => route.fulfill({
        status: 302, headers: { location: "/account#login-security" },
    }));
    await page.route("**/api/auth/account-security/withdrawal/*", route => route.fulfill({ json: { stage: "PROVED" } }));
    await page.goto("/account/withdrawal");
    await page.getByRole("button", { name: "탈퇴 재인증 시작" }).click();
    await page.getByRole("button", { name: "Google로 재인증" }).click();
    await expect(page.getByRole("heading", { name: "재인증 완료" })).toBeVisible();
    expect(await page.evaluate(() => JSON.stringify(sessionStorage))).not.toContain(receipt);
});

test("withdrawal allows cancellation and reports rejected and expired proof", async ({ page }) => {
    await session(page);
    await withdrawal(page);
    let rejected = 0;
    await page.route("**/api/auth/account-security/intents/*", route => route.fulfill({ json: { stage: "CANCELLED" } }));
    await page.route("**/api/auth/account-security/intents/*/password", route => ++rejected === 1 ?
        route.fulfill({ status: 403, json: { message: "비밀번호를 다시 확인해 주세요." } }) : route.fulfill({ status: 409 }));
    await page.route("**/api/auth/account-security/withdrawal/*", route => route.fulfill({ json: { stage: "EXPIRED" } }));
    await page.goto("/account/withdrawal");
    await page.getByRole("button", { name: "탈퇴 재인증 시작" }).click();
    await page.getByRole("button", { name: "탈퇴 취소" }).click();
    await expect(page.getByText("회원 탈퇴를 취소했습니다.")).toBeVisible();
    await page.getByRole("button", { name: "탈퇴 재인증 시작" }).click();
    for (let count = 0; count < 2; count++) {
        await page.getByLabel("현재 비밀번호").fill("synthetic");
        await page.getByRole("button", { name: "비밀번호로 재인증" }).click();
        if (count === 0) await expect(page.getByRole("main").getByRole("alert")).toContainText("비밀번호를 다시 확인");
    }
    await expect(page.getByRole("button", { name: "탈퇴 다시 시작" })).toBeVisible();
});

test("admin filters, changes member state and handles the final administrator guard", async ({ page }, info) => {
    await page.setViewportSize({ width: 390, height: 900 });
    await session(page, { admin: true, enabled: true });
    await page.route("**/api/admin/dashboard", route => route.fulfill({ status: 503 }));
    const target: AdminMember = { id: 12, status: "ACTIVE", kind: "STANDARD", password: true, google: false, naver: true, sessions: 3 };
    let writes = 0;
    await page.route("**/api/admin/sake-submissions/access", route => route.fulfill({ status: 204 }));
    await page.route("**/api/admin/members?*", route => {
        const params = new URL(route.request().url()).searchParams;
        if (params.get("after") === "12") return route.fulfill({ json: { items: [{ ...target, id: 24 }], nextAfter: null } });
        if (params.get("id") === "12") {
            expect(params.get("status")).toBe("ACTIVE");
            expect(params.get("kind")).toBe("STANDARD");
            expect(params.get("after")).toBe("0");
        }
        return route.fulfill({ json: { items: [target], nextAfter: params.get("id") ? null : 12 } });
    });
    await page.route("**/api/admin/members/12", route => route.fulfill({ json: target }));
    await page.route("**/api/admin/members/12/actions", route => {
        const { action, reason } = route.request().postDataJSON();
        expect(reason).toBe("SECURITY");
        writes++;
        if (writes === 1) return route.fulfill({ status: 409 });
        const sessionsRevoked = action === "RESUME" ? 0 : target.sessions;
        if (action === "SUSPEND") target.status = "SUSPENDED";
        if (action === "RESUME") target.status = "ACTIVE";
        target.sessions -= sessionsRevoked;
        return route.fulfill({ json: { status: target.status, sessionsRevoked } });
    });
    await page.goto("/admin");
    await page.getByRole("navigation", { name: "관리자 메뉴" }).getByRole("link", { name: "회원 관리" }).click();
    await page.getByRole("button", { name: "다음 페이지" }).click();
    await expect(page.getByRole("link", { name: "회원 #24" })).toBeVisible();
    await page.getByLabel("회원 상태").selectOption("ACTIVE");
    await page.getByLabel("회원 종류").selectOption("STANDARD");
    await page.getByLabel("회원 번호").fill("12");
    await page.getByRole("button", { name: "검색" }).click();
    await expect(page.getByRole("button", { name: "이전 페이지" })).toBeDisabled();
    await page.screenshot({ path: info.outputPath("admin-members-390.png") });
    await page.getByRole("link", { name: "회원 #12" }).click();
    const dialog = page.getByRole("dialog");
    for (const [index, action] of ["이용 정지", "이용 정지", "이용 정지 해제", "전체 세션 강제 폐기"].entries()) {
        if (index === 1) await expect(dialog.getByRole("alert")).toContainText("마지막 활성 관리자");
        if (!await dialog.isVisible()) await page.getByRole("button", { name: action, exact: true }).click();
        await dialog.getByLabel("조치 사유").selectOption("SECURITY");
        if (writes === 1) await page.screenshot({ path: info.outputPath("admin-action-390.png") });
        await dialog.getByRole("button", { name: action + " 확정" }).click();
        if (index === 0) {
            await expect(dialog.getByRole("alert")).toContainText("마지막 활성 관리자");
            expect(writes).toBe(1);
        } else await expect(dialog).toHaveCount(0, { timeout: 3000 });
    }
    expect(writes).toBe(4);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.screenshot({ path: info.outputPath("admin-member-1440.png") });
});

test("onboarding completes when the initial benefit is limited", async ({ page }) => {
    await session(page);
    let completed = false;
    await page.route("**/api/user/me", route => route.fulfill({ json: {
        memberNo: 7, email: null, roles: ["ROLE_USER"], onboardingRequired: !completed,
    } }));
    const credits = {
        balance: 0, availableBalance: 0, legacyBalance: 0, onboardingFreeBalance: 0, freeUsedToday: 0,
        freeDailyLimit: 3, freeRemainingToday: 0, freeExpiresAtEpoch: null, resetsAtEpoch: 0,
        eligibleCategories: [], grantPending: false, hasExpiredGrant: false, initialBenefitLimited: true,
    };
    await page.route("**/api/user/account", route => route.fulfill({ json: { name: "검증 회원", balance: 0, credits } }));
    await page.route("**/api/user/onboarding**", route => {
        const path = new URL(route.request().url()).pathname;
        if (path.endsWith("/policy")) return route.fulfill({ json: {
            enabled: true, grantEnabled: true, siteKey: "fixture", action: "onboarding_grant",
        } });
        if (path.endsWith("/verification")) return route.fulfill({ json: {
            id, state: "VERIFIED", expiresAt: Math.floor(Date.now() / 1000) + 180, retryAt: null, retrySameToken: false,
        } });
        if (path.endsWith("/complete")) {
            completed = true;
            return route.fulfill({ json: credits });
        }
        return route.fulfill({ json: {
            stage: completed ? "COMPLETE" : "VERIFICATION_PENDING", version: completed ? 5 : 4, displayName: "검증 회원",
        } });
    });
    await page.goto("/onboarding");
    await page.getByRole("button", { name: "온보딩 완료" }).click();
    await expect(page).toHaveURL(/\/account$/);
    await expect(page.getByText("이전 가입 혜택이 확인되어 최초 무료 크레딧은 지급되지 않았습니다.")).toBeVisible();
    await expect(page.getByText("잔여 크레딧 0개")).toBeVisible();
    await expect(page.getByRole("link", { name: "내 사케 제보" })).toBeVisible();
});

test("dashboard separates loading, failure and empty periods on manual refresh", async ({ page }, info) => {
    await session(page, { admin: true, enabled: true });
    await page.route("**/api/admin/sake-submissions/access", route => route.fulfill({ status: 204 }));
    let resume!: () => void;
    const waiting = new Promise<void>(resolve => { resume = resolve; });
    // 개발 모드의 마운트 중 취소된 요청과 사용자의 새로고침을 구분한다.
    let recovered = false;
    let refreshes = 0;
    await page.route("**/api/admin/dashboard", async route => {
        if (!recovered) {
            await waiting;
            return route.fulfill({ status: 503 });
        }
        refreshes++;
        const period = { today: 0, last7: 0, last30: 0 };
        return route.fulfill({ json: {
            asOfEpoch: 1738335599, members: { total: 1, active: 1, onboarded: 0 },
            catalog: { total: 0, breweries: 0, withImage: 0, withoutImage: 0 },
            credits: { issued: 0, spent: 0, expired: 0, valid: 0 },
            reviews: { pending: 0, revision: 0, approved: 0, rejected: 0 },
            signups: period, requests: period, completed30: 0, failed30: 0,
            days: Array.from({ length: 30 }, (_, i) => ({
                date: "2025-01-" + String(i + 2).padStart(2, "0"), signups: 0, requests: 0,
            })),
        } });
    });
    await page.goto("/admin");
    await expect(page.getByText("현황을 불러오는 중입니다.")).toBeVisible();
    resume();
    await expect(page.getByRole("alert").filter({ hasText: "현황을 불러오지 못했습니다" })).toBeVisible();
    await expect(page.locator("main dd")).toHaveCount(0);
    const refresh = page.getByRole("button", { name: "새로고침", exact: true });
    recovered = true;
    await refresh.focus();
    await page.keyboard.press("Enter");
    await expect(page.getByText("해당 기간 기록이 없습니다.")).toHaveCount(2);
    await page.getByText("일별 수치 보기").click();
    await expect(page.locator("tbody tr")).toHaveCount(30);
    expect(refreshes).toBe(1);
    await captureAdmin(page, info, "dashboard");
});

test("catalog filters survive detail, conflict and reviewed patch", async ({ page }, info) => {
    await session(page, { admin: true, enabled: true });
    await page.route("**/api/admin/sake-submissions/access", route => route.fulfill({ status: 204 }));
    const sake = { no: 47, nameJa: "試験酒", nameKo: "검증 사케", breweryNo: 1, breweryJa: "醸造",
        prefecture: "北海道", sakeType: "純米酒", hasProfile: true, version: "one", acidity: "1.3", imageUrl: null };
    let writes = 0;
    await page.route("**/api/admin/sakes*", route => {
        const after = new URL(route.request().url()).searchParams.has("after");
        return route.fulfill({ json: { items: [sake], next: after ? null : 47, regions: ["北海道"], types: ["純米酒"] } });
    });
    await page.route("**/api/admin/sakes/47/history*", route => route.fulfill({ json: { entries: [], next: null } }));
    await page.route("**/api/admin/sakes/47", route => {
        if (route.request().method() === "GET") return route.fulfill({ json: { sake, sources: [], types: ["純米酒"] } });
        expect(route.request().method()).toBe("PATCH");
        expect(route.request().postDataJSON()).toEqual({ version: sake.version, changes: { acidity: "1.4" } });
        if (++writes === 1) {
            sake.version = "two";
            return route.fulfill({ status: 409 });
        }
        sake.acidity = "1.4";
        return route.fulfill({ status: 204 });
    });
    await page.goto("/admin/sakes");
    const main = page.getByRole("main");
    await main.getByRole("link", { name: "다음 페이지" }).click();
    await expect(page).toHaveURL(/after=47/);
    await page.getByLabel("상품명 또는 양조장").fill("검증");
    await page.locator('select[name="region"]').selectOption("北海道");
    await page.locator('select[name="image"]').selectOption("false");
    await main.getByRole("button", { name: "검색", exact: true }).click();
    await expect(page).toHaveURL(/image=false/);
    expect(page.url()).not.toContain("after=");
    await captureAdmin(page, info, "sake-directory");
    await main.getByRole("link", { name: "상세", exact: true }).click();
    await expect(page.getByRole("heading", { name: "사케 상세" })).toBeVisible();
    await captureAdmin(page, info, "sake-detail");
    for (const width of [390, 1440]) {
        await page.setViewportSize({ width, height: 900 });
        await main.getByRole("link", { name: "정보 수정" }).click();
        const acidity = main.getByRole("textbox", { name: /^산도/ });
        await expect(acidity).toHaveValue("1.3");
        await expect(main.locator('nav a[aria-current="page"]')).toHaveText("사케 관리");
        await acidity.fill("1.2345");
        const confirm = page.getByRole("button", { name: /변경 내용 확인/ });
        await expect(confirm).toBeDisabled();
        await acidity.fill("1.4");
        const infoTab = page.getByRole("tab", { name: "기본 정보" });
        await infoTab.focus();
        await page.keyboard.press("End");
        await expect(page.getByRole("tab", { name: "변경 이력" })).toHaveAttribute("aria-selected", "true");
        await page.keyboard.press("Home");
        await expect(acidity).toHaveValue("1.4");
        if (width === 390) await captureAdmin(page, info, "sake-edit");
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
        await confirm.click();
        await expect(page.getByRole("dialog")).toContainText("변경 전 · 1.3");
        await page.getByRole("button", { name: "저장 확정" }).click();
        if (width === 390) {
            await expect(main.getByRole("alert")).toContainText("다시 조회");
            page.once("dialog", d => d.accept());
            await main.getByRole("link", { name: "다시 조회" }).click();
        }
    }
    await expect(main.getByRole("status")).toHaveText("상품 정보를 저장했습니다.");
    await main.getByRole("link", { name: "상세 보기" }).click();
    await expect(main.getByText("1.4", { exact: true })).toBeVisible();
    await main.getByRole("link", { name: "목록으로" }).click();
    await expect(page.getByLabel("상품명 또는 양조장")).toHaveValue("검증");
    await expect(page.locator('select[name="region"]')).toHaveValue("北海道");
    expect(writes).toBe(2);
});

test("registers a sake after review and reads its paged history", async ({ page }, info) => {
    await session(page, { admin: true, enabled: true });
    await page.route("**/api/admin/sake-submissions/access", route => route.fulfill({ status: 204 }));
    await page.route("**/api/user/catalog/breweries*", route => route.fulfill({
        json: { items: [{ no: 1, ja: "試験蔵", ko: "검증 양조장" }], hasMore: false },
    }));
    let writes = 0;
    await page.route(url => url.pathname === "/api/admin/sakes", route => {
        if (route.request().method() === "POST") {
            expect(route.request().postDataJSON()).toEqual({
                fields: { nameJa: "試験酒", nameKo: "검증 사케", breweryNo: "1", sourceUrl: null },
            });
            return ++writes === 1 ? route.fulfill({ status: 409 }) : route.fulfill({ status: 201, json: { no: 47 } });
        }
        return route.fulfill({ json: { items: [], next: null, regions: [], types: [] } });
    });
    await page.route("**/api/admin/sakes/47", route => route.fulfill({ json: {
        sake: { no: 47, nameJa: "試験酒", nameKo: "검증 사케", breweryNo: 1, hasProfile: true, version: "one" },
        sources: [], types: [],
    } }));
    await page.route("**/api/admin/sakes/47/history*", route => {
        const before = new URL(route.request().url()).searchParams.get("before");
        return route.fulfill({ json: { entries: before ? [] : [
            { id: 24, actorNo: 7, origin: "ADMIN_CREATE", occurredAt: "2026-12-19T09:00:00",
                changes: { nameKo: { before: null, after: "검증 사케" } } },
        ], next: before ? null : 24 } });
    });
    await page.setViewportSize({ width: 390, height: 900 });
    await page.goto("/admin/sakes");
    await page.getByRole("link", { name: "신규 등록" }).click();
    await page.getByRole("button", { name: "등록 내용 확인" }).click();
    await expect(page.getByText("필수 항목입니다.").first()).toBeVisible();
    await page.getByRole("textbox", { name: /한국어 상품명/ }).fill("검증 사케");
    await page.getByRole("textbox", { name: /일본어 상품명/ }).fill("試験酒");
    await page.getByRole("button", { name: "양조장 선택" }).click();
    await page.getByRole("button", { name: /검증 양조장/ }).click();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await captureAdmin(page, info, "sake-create", true);
    await page.getByRole("button", { name: "등록 내용 확인" }).click();
    await page.getByRole("button", { name: "등록 확정" }).click();
    await expect(page.getByRole("main").getByRole("alert")).toContainText("동일 상품");
    await expect(page.getByRole("textbox", { name: /한국어 상품명/ })).toHaveValue("검증 사케");
    await page.getByRole("button", { name: "등록 내용 확인" }).click();
    await page.getByRole("button", { name: "등록 확정" }).click();
    await expect(page).toHaveURL(/\/admin\/sakes\/47/);
    await page.setViewportSize({ width: 1440, height: 900 });
    await page.getByRole("tab", { name: "변경 이력" }).click();
    await expect(page.getByText("변경 후 · 검증 사케")).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    await captureAdmin(page, info, "sake-history");
    await page.getByRole("button", { name: "이전 이력" }).click();
    await expect(page.getByText("기록된 변경 이력이 없습니다.")).toBeVisible();
    expect(writes).toBe(2);
});

test("keeps the registered sake while retrying its optional image", async ({ page }, info) => {
    await session(page, { admin: true, enabled: true });
    await page.route("**/api/admin/sake-submissions/access", route => route.fulfill({ status: 204 }));
    await page.route("**/api/admin/sakes/image-capability", route => route.fulfill({ json: true }));
    await page.route("**/api/user/catalog/breweries*", route => route.fulfill({
        json: { items: [{ no: 1, ja: "試験蔵", ko: "검증 양조장" }], hasMore: false },
    }));
    const job = "f340963c-eb2b-42c9-b3ad-d3d22d2693b1";
    let creates = 0;
    let uploads = 0;
    let state = "";
    const bottle = Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" width="160" height="200"><rect width="160" height="200" fill="#e8e0cf"/><path fill="#285249" d="M67 21h26v40l17 28v81a8 8 0 0 1-8 8H58a8 8 0 0 1-8-8V89l17-28z"/><rect x="54" y="108" width="52" height="47" fill="#fff1c9"/><rect x="68" y="20" width="24" height="12" fill="#39352e"/><path stroke="#765c46" d="M64 124h32m-29 9h26"/></svg>');
    const bytes = await sharp(bottle).png().toBuffer();
    await page.route(url => url.pathname === "/api/admin/sakes", route => {
        if (route.request().method() === "GET")
            return route.fulfill({ json: { items: [], next: null, regions: [], types: [] } });
        creates++;
        return route.fulfill({ status: 201, json: { no: 47 } });
    });
    await page.route("**/api/admin/sakes/47/image-rights", route => route.fulfill({ json: {
        item: { no: 47, sourceType: state === "PUBLISHED" ? "ADMIN" : "NONE",
            publicState: state === "PUBLISHED" ? "PUBLIC" : state === "REMOVED" ? "STOPPED" : "NONE" },
        sourceHost: null, events: [],
    } }));
    await page.route("**/api/images/sakes/47/" + job, route => route.fulfill({ contentType: "image/png", body: bytes }));
    await page.route("**/api/admin/sakes/47/image", route => route.fulfill({ json: {
        enabled: true, removalEnabled: true, version: "before", imageUrl: state === "PUBLISHED" ? "/api/images/sakes/47/" + job : null,
        sourceType: state === "PUBLISHED" ? "ADMIN" : null,
        rightsState: state === "PUBLISHED" ? "PUBLIC_WEB" : null,
        pending: state === "UPLOAD" || state === "REVIEW" ? { id: job, state, expired: false } : null,
    } }));
    await page.route("**/api/admin/sakes/47/image/jobs", route => {
        state = "UPLOAD";
        return route.fulfill({ json: { id: job, state, expired: false } });
    });
    await page.route("**/review-image/uploads", route => {
        expect(route.request().headers()["x-image-target"]).toBe("SAKE");
        expect(route.request().headers()["idempotency-key"]).toBe(job);
        if (++uploads === 1) return route.fulfill({ status: 503 });
        state = "REVIEW";
        return route.fulfill({ json: { id: job, state, expired: false } });
    });
    await page.route("**/image/jobs/*/preview", route => route.fulfill({ contentType: "image/png", body: bytes }));
    await page.route("**/image/jobs/*/approval", route => {
        state = "PUBLISHED";
        return route.fulfill({ json: { id: job, state, expired: false } });
    });
    await page.route("**/api/admin/sakes/47/image/remove", route => {
        state = "REMOVED";
        return route.fulfill({ json: { id: job, state, expired: false } });
    });

    await page.setViewportSize({ width: 390, height: 900 });
    await page.goto("/admin/sakes/new");
    await page.getByRole("textbox", { name: /한국어 상품명/ }).fill("검증 사케");
    await page.getByRole("textbox", { name: /일본어 상품명/ }).fill("試験酒");
    await page.getByRole("button", { name: "양조장 선택" }).click();
    await page.getByRole("button", { name: /검증 양조장/ }).click();
    const upload = page.getByLabel(/JPEG 또는 PNG 파일/);
    await upload.setInputFiles({ name: "fixture.txt", mimeType: "text/plain", buffer: Buffer.from("not an image") });
    await expect(page.getByRole("alert").filter({ hasText: "10 MiB 이하" })).toBeVisible();
    const transfer = await page.evaluateHandle(base64 => {
        const data = Uint8Array.from(atob(base64), char => char.charCodeAt(0));
        const files = new DataTransfer();
        files.items.add(new File([data], "fixture.png", { type: "image/png" }));
        return files;
    }, bytes.toString("base64"));
    await page.getByText("파일을 여기에 놓거나 아래에서 선택하세요.").dispatchEvent("drop", { dataTransfer: transfer });
    await transfer.dispose();
    await expect(page.getByText("선택한 파일 미리보기", { exact: true })).toBeVisible();
    await page.getByRole("button", { name: "파일 선택 취소" }).click();
    await expect(page.getByText("선택한 파일 미리보기", { exact: true })).toHaveCount(0);
    await upload.setInputFiles({ name: "fixture.png", mimeType: "image/png", buffer: bytes });
    await page.getByLabel("이미지 출처 URL").fill("https://example.invalid/source");
    await page.getByRole("button", { name: "등록 내용 확인" }).click();
    await page.getByRole("button", { name: "등록 확정" }).click();
    await expect(page.getByText(/상품이 등록되었습니다/)).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
    const panel = page.locator("#primary-image");
    await expect(panel.getByRole("img", { name: "선택한 파일 미리보기" })).toHaveAttribute("src", /^blob:/);
    await page.screenshot({ path: info.outputPath("sake-image-390.png"), fullPage: true });
    const dialog = page.getByRole("dialog");
    for (let n = 0; n < 2; n++) {
        await panel.getByRole("button", { name: "검수용 이미지 업로드" }).click();
        await dialog.getByRole("button", { name: "확정", exact: true }).click();
        if (n === 0) await expect(panel.getByRole("alert")).toContainText("재시도");
    }
    await expect(panel.getByText("검수용 이미지", { exact: true })).toBeVisible();
    await page.setViewportSize({ width: 1440, height: 900 });
    await expect(panel.getByRole("img", { name: "검수용 이미지" })).toHaveAttribute("src", /^blob:/);
    await captureAdmin(page, info, "sake-image-review", true);
    await panel.getByLabel("공개 이용 권리 근거").fill("합성 권리 근거");
    await panel.getByRole("button", { name: "대표 이미지 공개 승인" }).click();
    await dialog.getByRole("button", { name: "확정", exact: true }).click();
    await expect(panel.getByText("공개 허용", { exact: true })).toBeVisible();
    await panel.getByRole("button", { name: "대표 이미지 제거" }).click();
    await expect(dialog.getByRole("button", { name: "확정", exact: true })).toBeDisabled();
    await dialog.getByRole("button", { name: "돌아가기" }).click();
    await expect(panel.getByText("공개 허용", { exact: true })).toBeVisible();
    await panel.getByRole("button", { name: "대표 이미지 제거" }).click();
    await dialog.getByLabel("대표 이미지 제거 사유").fill("테스트 이미지 제거");
    await captureAdmin(page, info, "sake-image-remove");
    await dialog.getByRole("button", { name: "확정", exact: true }).click();
    await expect(panel.getByText("공개 중단된 대표 이미지", { exact: true })).toBeVisible();
    expect(creates).toBe(1);
    expect(uploads).toBe(2);
});
