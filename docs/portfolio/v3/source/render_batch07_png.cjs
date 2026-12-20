const { chromium } = require("playwright");
const path = require("node:path");

async function main() {
    const root = path.resolve(__dirname, "..");
    const browser = await chromium.launch({
        executablePath: "/usr/bin/chromium",
        args: ["--no-sandbox"],
    });
    try {
        for (const stem of ["SZ-13_historical_cache_performance", "SZ-14_test_qa_evidence_cards"]) {
            const page = await browser.newPage({ deviceScaleFactor: 1.5 });
            await page.route("http://svg.local/diagram.svg", route => route.fulfill({
                path: path.join(root, "rendered", "svg", stem + ".svg"),
                contentType: "image/svg+xml",
            }));
            await page.goto("http://svg.local/diagram.svg");
            const viewport = await page.evaluate(() => {
                const { width, height } = document.documentElement.viewBox.baseVal;
                return { width: Math.ceil(width), height: Math.ceil(height) };
            });
            await page.setViewportSize(viewport);
            await page.screenshot({ path: path.join(root, "rendered", "png", stem + ".png") });
            await page.close();
        }
    } finally {
        await browser.close();
    }
}

main().catch(error => {
    console.error(error);
    process.exitCode = 1;
});
