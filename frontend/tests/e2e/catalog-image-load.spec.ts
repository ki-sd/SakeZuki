import {expect, test} from "@playwright/test";
import type {Request} from "@playwright/test";
import type {SakeListResponse} from "../../types/sake";

const managedPath = /^\/api\/(?:user\/catalog-images|images\/sakes)\//;

for (const fixture of [
    {group: "Single", count: 1, delay: 100, login: true},
    {group: "Four", count: 4, delay: 100, login: true},
    {group: "Page", count: 12, delay: 250, login: true},
    {group: "Twenty", count: 20, delay: 500, login: true},
    {group: "Public", count: 12, delay: 250, login: false},
    {group: "Mixed", count: 20, delay: 100, login: true},
]) {
    test(`R14 real managed catalog ${fixture.group}`, async ({page, request}) => {
        test.setTimeout(60_000);
        await page.setViewportSize({width: 1440, height: 3600});
        const term = `R14CatalogFixture${fixture.group}`;
        const params = {fd: term};
        const first = await request.get("/api/sake/list", {params});
        expect(first.status()).toBe(200);
        const data: SakeListResponse = await first.json();
        if (fixture.count > 12) {
            const second = await request.get("/api/sake/list", {params: {...params, page: 2}});
            expect(second.status()).toBe(200);
            const next: SakeListResponse = await second.json();
            // Use both real pages to exercise a 20-image grid without changing production pagination.
            data.list.push(...next.list);
            await page.route(url => url.pathname === "/api/sake/list" && url.searchParams.get("fd") === term,
                route => route.fulfill({json: data}));
        }
        expect(data.list).toHaveLength(fixture.count);
        const paths = new Set(data.list.map(item => item.imageUrl!));
        expect(paths.size).toBe(fixture.count);
        for (const path of paths) expect(path).toMatch(managedPath);

        if (fixture.login) {
            await page.goto("/login?returnTo=%2Fsake");
            await page.getByLabel("이메일", {exact: true}).fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
            await page.getByLabel("비밀번호", {exact: true}).fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
            await page.getByRole("button", {name: "이메일로 로그인"}).click();
            await expect(page).toHaveURL("/sake");
        }
        const active = new Set<Request>();
        const requested = new Set<string>();
        const statuses: Record<number, number> = {};
        let starts = 0, peak = 0, cancelled = 0, firstStart = 0;
        page.on("request", imageRequest => {
            const path = new URL(imageRequest.url()).pathname;
            if (!paths.has(path)) return;
            if (!firstStart) firstStart = performance.now();
            requested.add(path);
            starts++;
            active.add(imageRequest);
            peak = Math.max(peak, active.size);
        });
        page.on("response", response => {
            if (!paths.has(new URL(response.url()).pathname)) return;
            const status = response.status();
            statuses[status] = (statuses[status] ?? 0) + 1;
        });
        page.on("requestfinished", finished => active.delete(finished));
        page.on("requestfailed", failed => {
            if (active.delete(failed)) cancelled++;
        });

        await page.goto(`/sake?fd=${term}`);
        const cards = page.getByRole("main").locator("article img");
        await expect(cards).toHaveCount(fixture.count);
        const loaded = () => cards.evaluateAll(images => images.filter(element => {
            const image = element as HTMLImageElement;
            return image.complete && image.naturalWidth > 0 && !image.src.endsWith("/images/sake-placeholder.png");
        }).length);

        const baseline = process.env.IMAGE_LIST_BASELINE === "1";
        if (baseline) {
            await expect.poll(() => requested.size).toBe(fixture.count);
            await expect.poll(() => active.size).toBe(0);
            // Old clients have no recovery timer. Wait for onError and image decoding to settle.
            await expect.poll(async () => await loaded() + await cards.locator('xpath=self::img[contains(@src, "sake-placeholder")]').count())
                .toBe(fixture.count);
        } else {
            await expect.poll(loaded, {timeout: 20_000}).toBe(fixture.count);
            expect(starts).toBeLessThanOrEqual(fixture.count * 4);
        }
        const displayed = await loaded();
        const browserTimedPeak = await page.evaluate(urls => {
            const points = performance.getEntriesByType("resource").flatMap(entry => {
                const timing = entry as PerformanceResourceTiming;
                if (!urls.includes(new URL(timing.name).pathname) || timing.responseEnd <= timing.startTime) return [];
                return [{time: timing.startTime, change: 1}, {time: timing.responseEnd, change: -1}];
            }).sort((a, b) => a.time - b.time || a.change - b.change);
            let active = 0, max = 0;
            for (const point of points) max = Math.max(max, active += point.change);
            return max;
        }, [...paths]);
        console.log("R14 metrics " + JSON.stringify({
            group: fixture.group, count: fixture.count, delayMs: fixture.delay, starts, peak, browserTimedPeak, cancelled, statuses,
            displayed, placeholders: fixture.count - displayed, settledMs: Math.round(performance.now() - firstStart),
        }));
        // XHR can settle before Playwright publishes its requestfinished event.
        // Resource timing tracks browser transport; the queue unit test holds live slots directly.
        if (!baseline) {
            expect(browserTimedPeak).toBeGreaterThan(0);
            expect(browserTimedPeak).toBeLessThanOrEqual(3);
        }
        if (baseline && fixture.count > 4) {
            expect(statuses[503]).toBeGreaterThan(0);
            expect(displayed).toBeLessThan(fixture.count);
        }
    });
}
