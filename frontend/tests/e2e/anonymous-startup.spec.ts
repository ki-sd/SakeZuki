import { expect, test, type Page, type Route } from "@playwright/test";

async function verifyStartup(page: Page, apiPath: string, navigate: () => Promise<unknown>) {
    let markReadStarted!: () => void;
    const readStarted = new Promise<void>(resolve => { markReadStarted = resolve; });
    const refreshUrl = "**/api/auth/refresh";
    const publicUrl = (url: URL) => url.pathname === apiPath;
    const nav = page.getByRole("navigation", { name: "주 메뉴" });
    const refresh = async (route: Route) => {
        const response = await route.fetch();
        expect(response.status()).toBe(401);
        await readStarted;
        await route.fulfill({ response });
    };
    const publicRead = async (route: Route) => {
        markReadStarted();
        expect(await route.request().headerValue("Authorization")).toBeNull();
        const response = await route.fetch();
        expect(response.status()).toBe(200);
        // Wait for the application to consume the real 401 before returning the real public response.
        await expect(nav.getByRole("link", { name: "로그인", exact: true })).toBeVisible({ timeout: 15000 });
        await route.fulfill({ response });
    };
    await page.route(refreshUrl, refresh);
    await page.route(publicUrl, publicRead);
    const refreshResponse = page.waitForResponse(response => new URL(response.url()).pathname === "/api/auth/refresh");
    const publicResponse = page.waitForResponse(response => publicUrl(new URL(response.url())));
    const [, rejectedRefresh, successfulRead] = await Promise.all([navigate(), refreshResponse, publicResponse]);
    expect(rejectedRefresh.status()).toBe(401);
    expect(successfulRead.status()).toBe(200);
    await page.unroute(refreshUrl, refresh);
    await page.unroute(publicUrl, publicRead);
    return successfulRead.json();
}

const cases = [
    { url: "/", api: "/api/examples/recommendations" },
    { url: "/sake", api: "/api/sake/list" },
    { url: "/sake/1", api: "/api/sake/1" },
    { url: "/examples", api: "/api/examples/recommendations" },
    { url: "/recommend?mode=FOOD&sakeNo=1", api: "/api/sake/1" },
];

for (const { url, api } of cases) {
    test(`fresh anonymous ${url} renders the public response delivered after refresh 401`, async ({ page }) => {
        test.setTimeout(60000);
        const content = await verifyStartup(page, api, () => page.goto(url, { waitUntil: "domcontentloaded" }));
        const main = page.getByRole("main");
        if (url === "/sake/1") {
            await expect(main.getByRole("heading", { name: content.nameKo || content.nameJa })).toBeVisible();
        } else if (url.startsWith("/recommend")) {
            await expect(main.getByLabel("사케 이름", { exact: true })).toHaveValue(content.nameKo || content.nameJa);
        } else if (url === "/sake") {
            await expect(main.locator(`a[href="/sake/${content.list[0].no}"]`)).toBeVisible();
            const reloaded = await verifyStartup(page, api, () => page.reload({ waitUntil: "domcontentloaded" }));
            await expect(main.locator(`a[href="/sake/${reloaded.list[0].no}"]`)).toBeVisible();
        } else {
            await expect(main.getByRole("button", { name: content[0].title, exact: true })).toBeVisible();
            if (url === "/") {
                await page.getByRole("navigation", { name: "주 메뉴" }).getByRole("link", { name: "사케 목록" }).click();
                await expect(page).toHaveURL(/\/sake$/);
                const cards = main.locator('a[href^="/sake/"]');
                await expect(cards.first()).toBeVisible();
                const name = (await cards.first().getByRole("heading").textContent())!.trim();
                const search = page.waitForResponse(response => {
                    const requestUrl = new URL(response.url());
                    return requestUrl.pathname === "/api/sake/list" && requestUrl.searchParams.get("fd") === name;
                });
                await main.getByRole("textbox", { name: "사케 이름 검색" }).fill(name);
                await main.getByRole("button", { name: "검색", exact: true }).click();
                expect((await search).status()).toBe(200);
                await expect(main.getByRole("heading", { name, exact: true }).first()).toBeVisible();
            }
        }
    });
}
