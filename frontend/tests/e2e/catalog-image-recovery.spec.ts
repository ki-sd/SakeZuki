import {expect, test} from "@playwright/test";
import type {Page} from "@playwright/test";

const placeholder = "/images/sake-placeholder.png";
const pixel = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aB9sAAAAASUVORK5CYII=", "base64");
function imagePath(id: number, personal = false) {
    return `/api/${personal ? "user/catalog-images" : "images/sakes"}/${id}/fddddddd-aaaa-4444-bbbb-${String(id).padStart(12, "0")}`;
}

async function list(page: Page, ids: number[], personal = false, publicIds: number[] = []) {
    const items = [...publicIds, ...ids];
    await page.route(url => url.pathname === "/api/sake/list" && url.searchParams.get("fd") === "R14Mock",
        route => route.fulfill({json: {
            count: items.length, curpage: 1, totalpage: 1, startPage: 1, endPage: 1,
            list: items.map(no => ({no, nameJa: `Fixture ${no}`, imageUrl: imagePath(no, personal && !publicIds.includes(no))})),
        }}));
}

test("R14 retries only eligible 503 responses within attempt and time budgets", async ({page}) => {
    const ids = [701, 702, 703, 704, 705, 706, 707, 708];
    await list(page, ids);
    const tries = new Map<number, number[]>();
    await page.route("**/api/images/sakes/*/*", async route => {
        expect((await route.request().headerValue("Authorization")) === null).toBe(true);
        expect((await route.request().headerValue("Cookie")) === null).toBe(true);
        const id = Number(new URL(route.request().url()).pathname.split("/")[4]);
        const times = tries.get(id) ?? [];
        times.push(performance.now());
        tries.set(id, times);
        if (id === 704) return route.fulfill({status: 404});
        if (id === 705) return route.fulfill({contentType: "image/svg+xml", body: "<svg/>"});
        if (id === 706) return route.fulfill({status: 503, headers: {"Retry-After": "120"}});
        if (id === 707) return route.fulfill({status: 503, headers: {"X-Image-Retry": "no"}});
        if (id === 708) return route.fulfill({status: 403});
        if (id === 701 && times.length === 1) return route.fulfill({status: 503, headers: {"Retry-After": "1"}});
        if (id === 703 || (id === 702 && times.length <= 2)) return route.fulfill({status: 503});
        return route.fulfill({contentType: "image/png", body: pixel});
    });
    await page.goto("/sake?fd=R14Mock");
    for (const id of [701, 702]) {
        const image = page.getByRole("img", {name: `Fixture ${id}`, exact: true});
        await expect(image).toHaveAttribute("src", /^blob:/);
        await expect.poll(() => image.evaluate((element: HTMLImageElement) => element.naturalWidth)).toBe(1);
    }
    await expect.poll(() => tries.get(703)?.length).toBe(4);
    const attempts = ids.map(id => tries.get(id)?.length);
    expect(attempts).toEqual([2, 3, 4, 1, 1, 1, 1, 1]);
    expect(tries.get(701)![1] - tries.get(701)![0]).toBeGreaterThanOrEqual(1000);
    for (const id of ids.slice(2))
        await expect(page.getByRole("img", {name: `Fixture ${id}`, exact: true})).toHaveAttribute("src", placeholder);
});

async function login(page: Page, member: "LOGIN" | "SECOND") {
    await page.goto("/login?returnTo=%2Fsake%3Ffd%3DR14Mock");
    await page.getByLabel("이메일", {exact: true}).fill(process.env[`AUTH_TEST_${member}_EMAIL`]!);
    await page.getByLabel("비밀번호", {exact: true}).fill(process.env[`AUTH_TEST_${member}_PASSWORD`]!);
    await page.getByRole("button", {name: "이메일로 로그인"}).click();
    await expect(page).toHaveURL("/sake?fd=R14Mock");
}

test("R14 retires blobs, in-flight requests, queued requests and retry timers on account change", async ({page}) => {
    test.setTimeout(60_000);
    await page.addInitScript(() => {
        const created: string[] = [];
        const revoked: string[] = [];
        Object.assign(window, {imageObjectUrls: {created, revoked}});
        const create = URL.createObjectURL;
        const revoke = URL.revokeObjectURL;
        URL.createObjectURL = blob => {
            const result = create(blob);
            created.push(result);
            return result;
        };
        URL.revokeObjectURL = url => { revoked.push(url); revoke(url); };
    });

    const ids = Array.from({length: 9}, (_, index) => 801 + index);
    const publicIds = [811, 812, 813, 814, 815, 816];
    await list(page, ids, true, publicIds);
    await page.route("**/api/images/sakes/*/*", route => route.fulfill({contentType: "image/png", body: pixel}));
    const publicImages = publicIds.map(id => page.getByRole("img", {name: `Fixture ${id}`, exact: true}));
    const original = new Set<string>();
    const accountA: number[] = [], accountB: number[] = [];
    let retired = false;
    let release!: () => void;
    const held = new Promise<void>(resolve => { release = resolve; });
    await page.route("**/api/user/catalog-images/*/*", async route => {
        const auth = (await route.request().headerValue("Authorization"))!;
        const owner = Buffer.from(auth.split(".")[1], "base64url").toString();
        const subject = JSON.parse(owner).sub as string;
        const id = Number(new URL(route.request().url()).pathname.split("/")[4]);
        if (!retired) {
            original.add(subject);
            accountA.push(id);
            if (id === 801) return route.fulfill({contentType: "image/png", body: pixel});
            if (id === 802) return route.fulfill({status: 503, headers: {"Retry-After": "2"}});
            await held;
            await route.fulfill({contentType: "image/png", body: pixel}).catch(() => {});
            return;
        }
        expect(original.has(subject)).toBe(false);
        accountB.push(id);
        return route.fulfill({status: 404});
    });

    try {
        await page.goto("/sake?fd=R14Mock");
        const first = page.getByRole("img", {name: "Fixture 801", exact: true});
        await expect(first).toHaveAttribute("src", placeholder);
        expect(accountA).toHaveLength(0);
        await login(page, "LOGIN");
        await expect(first).toHaveAttribute("src", /^blob:/);
        const url = (await first.getAttribute("src"))!;
        const publicUrls = await Promise.all(publicImages.map(async image => {
            await expect(image).toHaveAttribute("src", /^blob:/);
            return (await image.getAttribute("src"))!;
        }));
        await expect.poll(() => accountA.length).toBe(5);
        expect([...accountA].sort()).toEqual(ids.slice(0, 5));
        await page.getByRole("button", {name: "로그아웃", exact: true}).click();
        await expect(first).toHaveAttribute("src", placeholder);
        for (const [index, image] of publicImages.entries())
            await expect(image).toHaveAttribute("src", publicUrls[index]);
        expect(await page.evaluate(({privateUrl, publicUrls}) => {
            const state = (window as unknown as {imageObjectUrls: {created: string[]; revoked: string[]}}).imageObjectUrls;
            return state.created.filter(item => item === privateUrl).length === 1
                && state.revoked.filter(item => item === privateUrl).length === 1
                && publicUrls.every(url => state.created.includes(url) && !state.revoked.includes(url));
        }, {privateUrl: url, publicUrls})).toBe(true);

        // Keep the logged-out document alive past A's Retry-After before signing in as B.
        await new Promise(resolve => setTimeout(resolve, 2_200));
        expect(accountA).toHaveLength(5);
        retired = true;
        await login(page, "SECOND");
        release();
        await expect.poll(() => accountB.length).toBe(ids.length);
        expect([...accountB].sort()).toEqual(ids);
        expect(accountA).toHaveLength(5);
        await expect(page.locator("main article img[src^='blob:']")).toHaveCount(publicIds.length);
        for (const image of publicImages) await expect(image).toHaveAttribute("src", /^blob:/);
        await expect(first).toHaveAttribute("src", placeholder);
    } finally {
        release();
    }
});

test("R14 changing a managed URL and unmounting revoke the corresponding blobs", async ({page}) => {
    let src = imagePath(42);
    await page.route("**/api/sake/42", route => route.fulfill({json: {no: 42, nameJa: "Managed fixture", imageUrl: src}}));
    await page.route("**/api/images/sakes/*/*", route => route.fulfill({contentType: "image/png", body: pixel}));
    await page.goto("/sake/42");
    const image = page.getByRole("img", {name: "Managed fixture", exact: true});
    await expect(image).toHaveAttribute("src", /^blob:/);
    const old = (await image.getAttribute("src"))!;
    src = imagePath(43);
    await page.evaluate(() => {
        Object.defineProperty(document, "visibilityState", {configurable: true, value: "hidden"});
        window.dispatchEvent(new Event("visibilitychange"));
        Reflect.deleteProperty(document, "visibilityState");
        window.dispatchEvent(new Event("visibilitychange"));
    });
    await expect(image).not.toHaveAttribute("src", old);
    await expect(image).toHaveAttribute("src", /^blob:/);
    const current = (await image.getAttribute("src"))!;
    const revoked = (url: string) => page.evaluate(async blob => {
        try { await fetch(blob); return false; } catch { return true; }
    }, url);
    await expect.poll(() => revoked(old)).toBe(true);
    await page.getByRole("link", {name: "SakeZuki", exact: true}).click();
    await expect(page).toHaveURL("/");
    await expect.poll(() => revoked(current)).toBe(true);
});
