import { test, expect } from "@playwright/test";

test("lost recommendation response replays without charging twice; history reopening is free", async ({ page, context }) => {
    test.setTimeout(60000);
    test.skip(!process.env.AUTH_TEST_FOOD || !process.env.AUTH_TEST_LOGIN_EMAIL, "Requires the isolated synthetic credit fixtures");
    await page.goto("/login");
    await page.getByRole("textbox", { name: "이메일", exact: true }).fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
    await page.getByLabel("비밀번호", { exact: true }).fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
    await page.goto("/recommend");
    await expect(page.getByText(/잔여 크레딧 \d+개/)).toBeVisible();
    const label = page.getByText(/잔여 크레딧 \d+개/);
    const before = Number((await label.textContent())!.match(/\d+/)![0]);
    const input=page.getByRole("textbox", { name: "음식", exact: true });
    await input.fill(process.env.AUTH_TEST_FOOD!);
    const keys: string[]=[];
    await page.route("**/api/recommend/sake", async route => {
        keys.push(route.request().headers()["idempotency-key"]);
        const response=await route.fetch();expect(response.status()).toBe(200);
        // 서버의 확정 이후 브라우저 연결만 끊어 실제 응답 유실을 재현한다.
        await route.abort();
    });
    await page.getByRole("button", { name: "추천받기", exact: true }).click();
    const duplicate = page.getByRole("region", { name: "같은 조건의 추천 기록이 있습니다" });
    await duplicate.or(page.getByRole("dialog")).first().waitFor();
    if (await duplicate.isVisible())
        await page.getByRole("button", { name: "새로 추천받기 (1크레딧)", exact: true }).click();
    await page.getByRole("button", { name: "차감하고 추천받기", exact: true }).click();
    await expect(label).toContainText(`잔여 크레딧 ${before-1}개`);
    await page.unroute("**/api/recommend/sake");
    page.on("request", request => { if(new URL(request.url()).pathname==="/api/recommend/sake") keys.push(request.headers()["idempotency-key"]); });
    await page.getByRole("button", { name: "추천받기", exact: true }).click();
    await expect(page.getByText("E2E 당시 추천 이유").first()).toBeVisible();
    expect(keys).toHaveLength(2);expect(keys[0]).toBe(keys[1]);
    await expect(label).toContainText(`잔여 크레딧 ${before-1}개`);
    await page.goto("/account");
    await expect(page.getByText(`잔여 크레딧 ${before-1}개`,{exact:true})).toBeVisible();
    await page.getByRole("link",{name:"결과 다시 보기",exact:true}).first().click();
    await expect(page.getByRole("heading",{name:"이전 추천 결과"})).toBeVisible();
    await expect(page.getByText(`잔여 크레딧 ${before-1}개`,{exact:true})).toBeVisible();
    expect(keys).toHaveLength(2);
    expect((await context.cookies()).some(cookie=>cookie.name==="sakezuki_refresh"&&cookie.httpOnly)).toBe(true);
});

test("credit approval preserves input and requires a new choice after a category changes", async ({ page }, info) => {
    test.setTimeout(75000);
    expect(process.env.AUTH_TEST_LOGIN_EMAIL, "Requires isolated synthetic fixtures").toBeTruthy();
    await page.goto("/login");
    await page.getByRole("textbox", { name: "이메일", exact: true }).fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
    await page.getByLabel("비밀번호", { exact: true }).fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();

    const credits = {
        balance: 12, availableBalance: 5, legacyBalance: 2, onboardingFreeBalance: 10,
        freeUsedToday: 0, freeDailyLimit: 3, freeRemainingToday: 3, freeExpiresAtEpoch: 1894690800,
        resetsAtEpoch: 1893510000, eligibleCategories: ["ONBOARDING_FREE", "LEGACY"],
        grantPending: false, hasExpiredGrant: false, recommendationCost: 1,
    };
    let accountCredits = credits;
    await page.route("**/api/user/account", route => route.fulfill({ json: {
        name: "합성 日本語 회원 𠮷", demo: false, recommendationEnabled: true, verified: true,
        balance: accountCredits.balance, historyDays: 30, verificationAvailable: false, credits: accountCredits,
    } }));
    await page.route("**/api/user/recommendations/match", route => route.fulfill({ json: { match: null } }));
    const charged: { key: string; category: string; cost: string }[] = [];
    await page.route("**/api/recommend/sake", route => {
        const headers = route.request().headers();
        charged.push({ key: headers["idempotency-key"], category: headers["x-credit-category"], cost: headers["x-credit-cost"] });
        if (charged.length === 1) return route.fulfill({ status: 409, json: {
            code: "CREDIT_APPROVAL_CHANGED",
            message: "사용할 크레딧 조건이 바뀌었습니다. 잔액을 확인한 뒤 다시 선택해 주세요.",
            credits: { ...credits, availableBalance: 2, freeUsedToday: 3, freeRemainingToday: 0, eligibleCategories: ["LEGACY"] },
        } });
        return route.fulfill({ json: { food: "합성 음식 日本の長い商品名", recommendations: [] } });
    });
    await page.goto("/recommend");
    const food = page.getByRole("textbox", { name: "음식", exact: true });
    await food.fill("합성 음식 日本の長い商品名");
    const submit = page.getByRole("button", { name: "추천받기", exact: true });
    const dialog = page.getByRole("dialog", { name: "추천 크레딧 확인" });
    for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 850 });
        await submit.click();
        await expect(dialog.getByRole("radio", { name: "온보딩 무료 크레딧" })).toBeChecked();
        await expect(dialog.getByText("다음 무료 한도 초기화", { exact: false })).toBeVisible();
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
        expect(await dialog.evaluate(element => element.scrollWidth)).toBeLessThanOrEqual(
            await dialog.evaluate(element => element.clientWidth),
        );
        await page.screenshot({ path: info.outputPath(`credit-confirmation-${width}.png`) });
        await page.keyboard.press("Escape");
        await expect(dialog).toHaveCount(0);
        await expect(submit).toBeFocused();
        await expect(food).toHaveValue("합성 음식 日本の長い商品名");
    }
    expect(charged).toHaveLength(0);

    await submit.click();
    const charge = dialog.getByRole("button", { name: "차감하고 추천받기", exact: true });
    await charge.click();
    const alert = dialog.getByRole("alert");
    await expect(alert).toBeFocused();
    await expect(charge).toBeDisabled();
    await expect(dialog.getByText("오늘의 무료 사용 한도를 모두 사용했습니다.")).toBeVisible();
    await expect(dialog.getByRole("radio", { name: "기존 크레딧" })).not.toBeChecked();
    await dialog.getByRole("radio", { name: "기존 크레딧" }).check();
    await charge.click();
    await expect(dialog).toHaveCount(0);
    await expect(food).toHaveValue("합성 음식 日本の長い商品名");
    await expect.poll(() => charged.map(({ category, cost }) => [category, cost])).toEqual([["ONBOARDING_FREE", "1"], ["LEGACY", "1"]]);
    expect(charged[0].key).not.toBe(charged[1].key);
    await expect(page.getByRole("region", { name: "추천 결과" })).toBeVisible();

    accountCredits = { ...credits, availableBalance: 2, freeUsedToday: 3, freeRemainingToday: 0,
        eligibleCategories: ["LEGACY"], hasExpiredGrant: true };
    await page.route("**/api/user/credits/ledger*", route => route.fulfill({ json: [{
        id: 1, referenceId: "synthetic-expiry", kind: "EXPIRE", delta: -1, balanceAfter: 12, createdAtEpoch: 1893510000,
    }] }));
    await page.goto("/account");
    for (const width of [320, 390, 768, 1440]) {
        await page.setViewportSize({ width, height: 850 });
        await expect(page.getByText("오늘의 무료 사용 한도를 모두 사용했습니다.")).toBeVisible();
        await expect(page.getByText("무료 크레딧 만료", { exact: true })).toBeVisible();
        expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
        await page.screenshot({ path: info.outputPath(`credit-account-${width}.png`), fullPage: true });
    }
});
