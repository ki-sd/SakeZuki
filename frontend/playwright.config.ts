import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
    testDir: "./tests/e2e",
    fullyParallel: false,
    workers: 1,
    timeout: 30000,
    reporter: process.env.GITHUB_ACTIONS === "true" ? [["list"], ["github"]] : "list",
    use: {
        baseURL: process.env.AUTH_TEST_BASE_URL ?? "http://localhost:3000",
        trace: "off", // Authentication responses and cookies must not be written to a trace archive.
        screenshot: "only-on-failure",
    },
    projects: [{
        name: "chromium",
        use: {
            ...devices["Desktop Chrome"],
            // The integration fixtures use loopback and may contain legacy external image URLs.
            launchOptions: {
                args: ["--no-proxy-server", "--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost"],
            },
        },
    }],
});
