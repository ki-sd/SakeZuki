import { expect, test, type Locator } from "@playwright/test";

const productName = "나오자네 특별 준마이";

async function productLayout(product: Locator) {
    const image = product.getByRole("img", { name: productName, exact: true });
    await expect(image).toHaveAttribute("src", /^blob:/);
    await expect.poll(() => image.evaluate((node: HTMLImageElement) => node.naturalWidth)).toBeGreaterThan(0);
    await expect(product.locator("dl dd").first()).toBeVisible();
    return product.evaluate(node => ({
        facts: [...node.querySelectorAll("dl > div")].map(fact => fact.textContent),
        links: [...node.querySelectorAll("a")].map(link => [link.textContent, link.getAttribute("href")]),
        productClass: node.className,
        factsClass: node.querySelector("dl")?.className,
        imageSize: [node.querySelector("img")?.clientWidth, node.querySelector("img")?.clientHeight],
    }));
}

test("public examples share the live recommendation product layout at 390px and 1440px", async ({ page, browser }, testInfo) => {
    test.setTimeout(90000);
    const comparisonContext = await browser.newContext({ baseURL: testInfo.project.use.baseURL });
    try {
        const example = await comparisonContext.newPage();
        await page.goto("/login");
        await page.getByRole("textbox", { name: "이메일", exact: true }).fill(process.env.AUTH_TEST_LOGIN_EMAIL!);
        await page.getByLabel("비밀번호", { exact: true }).fill(process.env.AUTH_TEST_LOGIN_PASSWORD!);
        await page.getByRole("button", { name: "이메일로 로그인" }).click();
        await expect(page.getByRole("button", { name: "로그아웃", exact: true })).toBeVisible();
        const detailResponse = await example.request.get("/api/sake/4");
        expect(detailResponse.ok()).toBe(true);
        const detail = await detailResponse.json();
        expect(detail.imageUrl).toMatch(/^\/api\/images\/sakes\/4\//);

        for (const direction of ["sake", "food"] as const) {
            await page.goto(direction === "sake" ? "/recommend?food=격리%20비교%20생선구이" : "/recommend?sakeNo=4");
            await expect(page.getByText(/잔여 크레딧 \d+개/)).toBeVisible();
            await page.getByRole("button", { name: "추천받기", exact: true }).click();
            await page.getByRole("button", { name: "차감하고 추천받기", exact: true }).click();
            const actualResult = page.getByRole("region", { name: "추천 결과" });
            await expect(actualResult.getByText(direction === "sake" ? "비교용 사케 추천 이유" : "비교용 음식 추천 이유").first()).toBeVisible();

            await example.goto("/examples");
            await example.getByRole("button", {
                name: direction === "sake" ? "생선구이에 어울리는 사케" : "나오자네 특별 준마이에 어울리는 안주",
            }).click();
            const exampleResult = example.getByRole("region", { name: "추천 결과" });
            const productOf = (result: Locator) => direction === "sake"
                ? result.getByRole("article").filter({ has: result.page().getByRole("link", { name: productName, exact: true }) })
                : result.getByRole("region", { name: "선택한 사케" });

            for (const width of [390, 1440]) {
                const viewport = { width, height: width === 390 ? 844 : 1000 };
                await page.setViewportSize(viewport);
                await example.setViewportSize(viewport);
                const actualProduct = productOf(actualResult);
                const exampleProduct = productOf(exampleResult);
                const actualLayout = await productLayout(actualProduct);
                const exampleLayout = await productLayout(exampleProduct);
                expect(exampleLayout).toEqual(actualLayout);
                await expect(exampleProduct.getByText("특별 준마이", { exact: true })).toBeVisible();
                for (const value of [detail.brewery.nameKo, detail.brewery.prefecture, detail.polishingRatio, detail.alcoholPercentage]) {
                    expect(value).toBeTruthy();
                    expect(exampleLayout.facts.some(fact => fact?.endsWith(value))).toBe(true);
                }
                if (direction === "food") {
                    await expect(exampleResult.getByRole("heading", { name: productName, exact: true })).toBeVisible();
                    expect(exampleLayout.facts).toContain(`니혼슈도${detail.sakeMeterValue}`);
                    await expect(exampleResult.getByText("구마가야산 사케무사시로 빚었습니다.", { exact: false })).toHaveCount(0);
                    await expect(exampleResult.getByText("고등어 껍질을 바삭하게 구우면", { exact: false })).toBeVisible();
                } else {
                    await expect(exampleProduct.getByText("기름 오른 고등어를 껍질째 바삭하게 구워 보세요.", { exact: false })).toBeVisible();
                }
                for (const view of [page, example]) {
                    expect(await view.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true);
                }
                if (process.env.SAKEZUKI_CAPTURE_PAIRING_UI === "1") {
                    await example.locator("header").screenshot({ path: testInfo.outputPath(`header-${width}.png`) });
                    await actualResult.screenshot({ path: testInfo.outputPath(`${direction}-actual-${width}.png`) });
                    await exampleResult.screenshot({ path: testInfo.outputPath(`${direction}-example-${width}.png`) });
                }
            }
        }
        await page.goto("/account");
        const foodReceipt = page.getByRole("listitem").filter({ has: page.getByRole("heading", { name: productName, exact: true }) }).getByRole("link", { name: "결과 다시 보기" });
        await expect(foodReceipt).toHaveCount(1);
        await foodReceipt.click();
        await expect(page.getByRole("heading", { name: "이전 추천 결과" })).toBeVisible();
        const storedResult = page.getByRole("region", { name: "추천 결과" });
        await expect(storedResult.getByText("비교용 음식 추천 이유").first()).toBeVisible();
        await expect(storedResult.getByText(detail.polishingRatio, { exact: true })).toBeVisible();
    } finally {
        await comparisonContext.close();
    }
});
