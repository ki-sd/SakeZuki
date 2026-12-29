import { expect, test } from "@playwright/test";
import type { SakeListResponse } from "../../types/sake";

test("the home and legacy catalog keep API order, URL conditions and history", async ({ page, request }) => {
    test.setTimeout(60000);
    const type = "純米酒";
    const filter = new URLSearchParams({ sakeType: type });
    const response = await request.get("/api/sake/list", { params: { sakeType: type, page: 2 } });
    expect(response.status()).toBe(200);
    const expected: SakeListResponse = await response.json();
    expect(expected.list.length).toBeGreaterThan(0);
    const cards = page.getByRole("main").locator('a[href^="/sake/"]');
    const ids = () => cards.evaluateAll(links => links.map(link => link.getAttribute("href")));
    const expectedLinks = expected.list.map(sake => `/sake/${sake.no}`);
    const typeButton = page.getByRole("button", { name: "준마이", exact: true });
    const catalogUrl = (url: URL) => url.pathname === "/" && url.searchParams.get("sakeType") === type && url.searchParams.get("page") === "2";

    await page.goto("/?keep=first&keep=second");
    await typeButton.click();
    await expect(typeButton).toHaveAttribute("aria-pressed", "true");
    await page.getByRole("button", { name: "2", exact: true }).click();
    await expect(page).toHaveURL(catalogUrl);
    await expect.poll(ids).toEqual(expectedLinks);
    expect(new URL(page.url()).searchParams.getAll("keep")).toEqual(["first", "second"]);
    await expect(page.getByRole("button", { name: "2", exact: true })).toHaveAttribute("aria-current", "page");
    await expect(page.locator('head link[rel="canonical"]')).toHaveAttribute("href", "/");

    await cards.first().click();
    await expect(page).toHaveURL(expectedLinks[0]);
    await expect(page.getByRole("heading", { name: expected.list[0].nameKo ?? expected.list[0].nameJa, exact: true })).toBeVisible();
    await page.goBack();
    await expect(page).toHaveURL(catalogUrl);
    await expect.poll(ids).toEqual(expectedLinks);
    await page.goForward();
    await expect(page).toHaveURL(expectedLinks[0]);

    filter.set("page", "2");
    await page.goto(`/sake?${filter}`);
    await expect.poll(ids).toEqual(expectedLinks);
    await expect(page.locator('head link[rel="canonical"]')).toHaveAttribute("href", "/");

    const name = expected.list[0].nameKo ?? expected.list[0].nameJa;
    const input = page.getByRole("textbox", { name: "사케 이름 검색" });
    await input.fill(name);
    await input.press("Enter");
    await expect(page).toHaveURL(url => url.pathname === "/sake" && url.searchParams.get("fd") === name
        && url.searchParams.get("sakeType") === type && !url.searchParams.has("page"));
    await expect(cards.getByRole("heading", { name, exact: true }).first()).toBeVisible();
    await page.reload();
    await expect(input).toHaveValue(name);
    await expect(typeButton).toHaveAttribute("aria-pressed", "true");
    await expect(cards.getByRole("heading", { name, exact: true }).first()).toBeVisible();
    await page.goBack();
    await expect(input).toHaveValue("");
    await expect.poll(ids).toEqual(expectedLinks);
});

test("the home cards retain the image fallback on missing and failed images", async ({ page }) => {
    await page.route("**/images/ui01-missing.png", route => route.fulfill({ status: 404 }));
    await page.route(url => url.pathname === "/api/sake/list", async route => {
        const original = await route.fetch();
        expect(original.status()).toBe(200);
        const data: SakeListResponse = await original.json();
        const [first, second] = data.list;
        data.list = [{ ...first, imageUrl: null }, { ...second, imageUrl: "/images/ui01-missing.png" }];
        await route.fulfill({ response: original, json: data });
    });
    const failure = page.waitForResponse(response => new URL(response.url()).pathname === "/images/ui01-missing.png");
    await page.goto("/");
    expect((await failure).status()).toBe(404);
    const images = page.getByRole("main").locator("article img");
    await expect(images).toHaveCount(2);
    for (const image of await images.all()) {
        await expect(image).toHaveAttribute("src", "/images/sake-placeholder.png");
        await expect.poll(() => image.evaluate((element: HTMLImageElement) => element.naturalWidth)).toBeGreaterThan(0);
    }
});

for (const role of ["LOGIN", "ADMIN"] as const) {
    test(`authenticated ${role} keeps navigation on the search home`, async ({ page }) => {
        test.setTimeout(60000);
        await page.goto("/login?returnTo=%2F");
        await page.getByLabel("이메일", { exact: true }).fill(process.env[`AUTH_TEST_${role}_EMAIL`]!);
        await page.getByLabel("비밀번호", { exact: true }).fill(process.env[`AUTH_TEST_${role}_PASSWORD`]!);
        await page.getByRole("button", { name: "이메일로 로그인" }).click();
        await expect(page).toHaveURL("/");
        await expect(page.getByRole("heading", { name: "사케 찾기", exact: true })).toBeVisible();
        const nav = page.getByRole("navigation", { name: "주 메뉴" });
        const admin = nav.getByRole("link", { name: "관리자 페이지", exact: true });
        const current = nav.locator('a[aria-current="page"]');
        await expect(current).toHaveText("사케 목록");
        await expect(nav.getByRole("link", { name: "관리자 검수" })).toHaveCount(0);
        await nav.getByRole("link", { name: "마이페이지", exact: true }).click();
        await expect(page).toHaveURL("/account");
        await expect(current).toHaveText("마이페이지");
        await expect(page.getByRole("heading", { name: "마이페이지", exact: true })).toBeVisible();
        if (role === "ADMIN") {
            const response = page.waitForResponse(r => new URL(r.url()).pathname === "/api/admin/dashboard");
            await admin.click();
            const report = await response;
            expect(report.status()).toBe(200);
            const { accounts } = await report.json();
            await expect(page.locator("dl > div").filter({ has: page.getByText("이용 가능 일반 회원", { exact: true }) })
                .locator("dd")).toHaveText(accounts.available.toLocaleString("ko-KR"));
            await expect(page).toHaveURL("/admin");
            await expect(current).toHaveText("관리자 페이지");
            await expect(page.getByRole("heading", { name: "대시보드" })).toBeVisible();
            const menu = page.getByRole("navigation", { name: "관리자 메뉴" });
            const selected = menu.locator('a[aria-current="page"]');
            await expect(selected).toHaveText("대시보드");
            const review = menu.getByRole("link", { name: "검수 관리" });
            await review.focus();
            await expect(review).toBeFocused();
            await page.keyboard.press("Enter");
            await expect(page).toHaveURL("/admin/submissions");
            await expect(selected).toHaveText("검수 관리");
            await page.goBack();
            await expect(selected).toHaveText("대시보드");
            await page.getByRole("link", { name: /사케 제보 검수/ }).click();
            await expect(page).toHaveURL("/admin/submissions");
            await expect(current).toHaveText("관리자 페이지");
            await page.getByRole("link", { name: "SakeZuki", exact: true }).click();
        } else {
            await expect(admin).toHaveCount(0);
            await nav.getByRole("link", { name: "사케 목록", exact: true }).click();
        }
        await expect(page).toHaveURL("/");
        await page.getByRole("link", { name: "사케 제보하기", exact: true }).click();
        await expect(page).toHaveURL("/account/submissions/new");
        await expect(current).toHaveText("마이페이지");
        await nav.getByRole("link", { name: "페어링", exact: true }).click();
        await expect(page).toHaveURL("/recommend");
        await expect(current).toHaveText("페어링");
    });
}
