import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import sharp from "sharp";

const api = "/api/admin/sake-submissions";
const path = "/admin/submissions";
const images = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR4nGOIN+nDihiGlgQAL6xIQe9WQiYAAAAASUVORK5CYII=", "base64");
type Account = "LOGIN" | "ADMIN" | "OTHER_ADMIN" | "SECOND";
const email = (account: Account) => process.env[`AUTH_TEST_${account}_EMAIL`]!;
const password = (account: Account) => process.env[`AUTH_TEST_${account}_PASSWORD`]!;
const heading = (page: Page, name: string) => page.getByRole("heading", { name, exact: true });

async function login(page: Page, account: Account, destination: string) {
    await page.goto("/login?returnTo=" + encodeURIComponent(destination));
    await page.getByLabel("이메일", { exact: true }).fill(email(account));
    await page.getByLabel("비밀번호", { exact: true }).fill(password(account));
    await page.getByRole("button", { name: "이메일로 로그인" }).click();
    await expect(page).toHaveURL(url => url.pathname === destination);
}

async function bearer(request: APIRequestContext, account: Account) {
    const { token, headerName } = await (await request.get("/api/auth/csrf")).json();
    const response = await request.post("/api/auth/login", {
        headers: { [headerName]: token }, data: { email: email(account), password: password(account) },
    });
    expect(response.status()).toBe(200);
    return { Authorization: "Bearer " + (await response.json()).accessToken };
}

async function setDeliveryFailure(request: APIRequestContext, asset: string | undefined, fail: boolean) {
    if (!asset) throw new Error("Image approval fixture has no attachment");
    const headers = await bearer(request, "ADMIN");
    const response = await request.post("/api/admin/e2e-delivery", { params: { asset, fail }, headers });
    expect(response.status()).toBe(204);
}

async function create(request: APIRequestContext, name: string, image: boolean | "jpeg", owner: Account = "LOGIN", auditTag?: string) {
    const headers = await bearer(request, owner);
    let attachmentId: string | undefined;
    if (image) {
        const response = await request.post("/api/user/sake-submissions/uploads", {
            headers: { ...headers, "Idempotency-Key": crypto.randomUUID() },
            multipart: { file: image === "jpeg"
                ? { name: "synthetic.jpg", mimeType: "image/jpeg", buffer: await sharp(images).jpeg().toBuffer() }
                : { name: "synthetic.png", mimeType: "image/png", buffer: images } },
        });
        expect(response.status()).toBe(201);
        attachmentId = (await response.json()).attachmentId;
    }
    const data = {
        sake: { ja: "管理検証酒 " + name, ko: name },
        brewery: { existingNo: 1 },
        variant: "검수 한정", capacityMl: 720, notes: auditTag,
        ...(attachmentId ? { attachmentId, imageRights: "합성 이미지 제공 근거", imageConsent: true } : {}),
    };
    const response = await request.post("/api/user/sake-submissions", {
        headers: { ...headers, "Idempotency-Key": crypto.randomUUID() }, data,
    });
    expect(response.status()).toBe(201);
    return { id: (await response.json()).id as string, attachmentId, data };
}

const button = (page: Page, name: string) => page.getByRole("button", { name, exact: true });
async function prepareApproval(page: Page, image: boolean, duplicates = true) {
    await button(page, image ? "이미지 포함 승인" : "이미지 없이 승인").click();
    const identity = page.getByRole("checkbox", { name: "중복 후보와 상품 동일성을 검토했습니다." });
    if (duplicates) {
        await expect(identity).toBeDisabled();
        await button(page, "중복 후보 확인").click();
    }
    await expect(identity).not.toBeChecked();
    await identity.check();
    await page.getByLabel("처리 사유").fill("검수 기준을 충족했습니다.");
    if (image) {
        await page.getByRole("checkbox", { name: "공개 웹 이용 권리를 확보했습니다." }).check();
        await page.getByLabel("권리 근거", { exact: true }).fill("검수한 합성 fixture의 공개 이용 근거");
        await page.getByLabel("권리 시작 (UTC)", { exact: true }).fill("2020-01-02T00:00");
    }
    await button(page, "확인 화면 열기").click();
}

async function assertViewport(page: Page, width: number) {
    await page.setViewportSize({ width, height: 900 });
    await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
}

test("admin authorization, immutable edits, member revision and text-only approval against Spring and MySQL", async ({ page, browser, baseURL }, info) => {
    test.setTimeout(95000);
    const member = await browser.newPage({ baseURL });
    try {
        await login(member, "LOGIN", "/account/submissions/new");
        await member.getByLabel("사케 일본어 이름 (필수)").fill("管理検証酒 관리자 텍스트 승인");
        await member.getByLabel("사케 한국어 이름 (필수)").fill("관리자 텍스트 승인");
        await member.getByLabel("새 양조장 제안").check();
        await member.getByLabel("양조장 일본어 이름 (필수)").fill("合成管理醸造社");
        await member.getByLabel("양조장 한국어 이름 (필수)").fill("합성 검수 양조장");
        await member.getByText("상품 세부 정보 (선택)", { exact: true }).click();
        await member.getByLabel("용량 (ml)").fill("720");
        await button(member, "제보 제출").click();
        await expect(member).toHaveURL(/\/account\/submissions\/[0-9a-f-]{36}$/);
        const memberPath = new URL(member.url()).pathname;
        const id = memberPath.split("/").at(-1)!;
        const url = path + "/" + id;
        let detailRequests = 0;
        page.on("request", outgoing => { if (new URL(outgoing.url()).pathname === api + "/" + id) detailRequests++; });
        await page.goto(url);
        await expect(page.getByText("관리자 화면은 로그인이 필요합니다.")).toBeVisible();
        const menu = page.getByRole("navigation", { name: "관리자 메뉴" });
        await expect(menu).toHaveCount(0);
        await expect(page.getByRole("link", { name: "관리자 페이지" })).toHaveCount(0);
        await login(page, "LOGIN", url);
        await expect(menu).toHaveCount(0);
        await expect(page.getByRole("alert").filter({ hasText: "관리자 권한이 필요합니다." })).toBeVisible();
        expect(detailRequests).toBe(0);

        await login(page, "ADMIN", path);
        await expect(heading(page, "사케 제보 검수")).toBeVisible();
        await expect(page.getByRole("link", { name: "관리자 텍스트 승인", exact: true })).toBeVisible();
        await assertViewport(page, 320);
        const nameFilter = page.getByRole("textbox", { name: "사케 이름" });
        await expect.poll(async () => (await nameFilter.boundingBox())?.width ?? 0).toBeGreaterThanOrEqual(150);
        await assertViewport(page, 1280);
        await page.screenshot({ path: info.outputPath("admin-queue.png"), fullPage: true });
        await page.getByRole("link", { name: "관리자 텍스트 승인", exact: true }).click();
        await expect(heading(page, "리비전 1 검토")).toBeVisible();
        await expect(menu.locator('a[aria-current="page"]')).toHaveText("검수 관리");
        for (const width of [320, 390, 768, 1280, 1440]) await assertViewport(page, width);

        await button(page, "관리자 리비전 수정").click();
        await page.getByLabel("사케 한국어 이름 (필수)").fill("관리자 텍스트 수정");
        await page.getByLabel("관리자 수정 사유").fill("표기를 정리했습니다.");
        await button(page, "관리자 리비전 확인").click();
        await button(page, "검수 작업 확정").click();
        await expect(heading(page, "리비전 2 검토")).toBeVisible();
        await expect(page.getByText("이전 · 관리자 텍스트 승인")).toBeVisible();
        await button(page, "보완 요청").click();
        await page.getByLabel("처리 사유").fill("용량을 확인해 주세요.");
        await button(page, "확인 화면 열기").click();
        await button(page, "검수 작업 확정").click();
        await expect(button(page, "보완 요청")).toHaveCount(0);

        await member.goto(memberPath);
        await expect(member.getByText("용량을 확인해 주세요.", { exact: true })).toBeVisible();
        await button(member, "보완하기").click();
        await member.getByLabel("사케 한국어 이름 (필수)").fill("관리자 텍스트 승인");
        await member.getByText("상품 세부 정보 (선택)", { exact: true }).click();
        await member.getByLabel("용량 (ml)").fill("750");
        const revised = member.waitForResponse(response => new URL(response.url()).pathname.endsWith(`/${id}/revisions`) && response.status() === 201);
        await button(member, "보완 제출").click();
        await revised;
        await page.reload();
        await expect(heading(page, "리비전 3 검토")).toBeVisible();
        await expect(menu.locator('a[aria-current="page"]')).toHaveText("검수 관리");
        await prepareApproval(page, false);
        await assertViewport(page, 320);
        await page.screenshot({ path: info.outputPath("admin-confirmation-mobile.png"), fullPage: true });
        const writes: { key?: string; body: string | null }[] = [];
        await page.route(`**${api}/${id}/approvals`, async intercepted => {
            writes.push({ key: intercepted.request().headers()["idempotency-key"], body: intercepted.request().postData() });
            if (writes.length === 1) await intercepted.abort();
            else await intercepted.continue();
        });
        await button(page, "검수 작업 확정").click();
        await expect(page.getByText("이전 응답이 확정되지 않았습니다.", { exact: false })).toBeVisible();
        await button(page, "같은 요청 다시 확인").click();
        await expect(heading(page, "승인 영수증")).toBeVisible();
        expect(writes[0].key).toBeTruthy();
        expect(writes).toEqual([writes[0],writes[0]]);
        await expect(page.getByRole("link", { name: /공개 상품 #/ })).toHaveAttribute("href", /^\/sake\/\d+$/);
        await page.getByRole("link", { name: /공개 상품 #/ }).click();
        await expect(heading(page, "관리자 텍스트 승인")).toBeVisible();
    } finally {
        await member.close();
    }
});

test("real image approval, storage failure, retry and public image rendering", async ({ page, request }, info) => {
    test.setTimeout(80000);
    const fixture = await create(request, "관리자 이미지 승인", true);
    const toggle = (fail: boolean) => setDeliveryFailure(request, fixture.attachmentId, fail);
    try {
        await toggle(true);
        const endpoint = "/api/admin/e2e-delivery";
        const asset = fixture.attachmentId!;
        expect((await request.post(endpoint, { params: { asset, fail: false } })).status()).toBe(401);
        const member = await bearer(request, "LOGIN");
        expect((await request.post(endpoint, { params: { asset, fail: false }, headers: member })).status()).toBe(403);
        const admin = await bearer(request, "ADMIN");
        const malformed: Record<string, string>[] = [
            { asset: "invalid", fail: "false" },
            { fail: "false" },
            { asset },
            { asset, fail: "invalid" },
        ];
        for (const params of malformed) {
            expect((await request.post(endpoint, { params, headers: admin })).status()).toBe(400);
        }
        // A rejected request must leave the attached asset's failure active.
        await setDeliveryFailure(request, crypto.randomUUID(), false);
        await login(page, "ADMIN", path + "/" + fixture.id);
        await button(page, "비공개 이미지 미리보기").click();
        await expect(page.getByAltText("관리자용 비공개 제보 이미지")).toHaveAttribute("src", /^blob:/);
        await prepareApproval(page, true);
        await button(page, "검수 작업 확정").click();
        await expect(page.getByText("이미지 승인 작업이 접수되었습니다.")).toBeVisible();
        await expect(page.getByText("DELIVERY_PUT_IO", { exact: true })).toBeVisible({ timeout: 15000 });
        await expect(heading(page, "승인 영수증")).toHaveCount(0);
        await page.screenshot({ path: info.outputPath("admin-image-retry.png"), fullPage: true });
    } finally { await toggle(false); }
    const interruptedFixture = crypto.randomUUID();
    try {
        // Simulate a preceding test that could not clear a different asset's fault.
        await setDeliveryFailure(request, interruptedFixture, true);
        await button(page, "승격 작업 재시도").click();
        await button(page, "검수 작업 확정").click();
        await expect(heading(page, "승인 영수증")).toBeVisible({ timeout: 18000 });
        await expect(page.getByText("이미지 포함 승인", { exact: true })).toBeVisible();
        const publicImage = page.waitForResponse(response =>
            new URL(response.url()).pathname.startsWith("/api/images/sakes/")
            && new URL(response.url()).pathname.endsWith("/" + fixture.attachmentId) && response.ok());
        await page.getByRole("link", { name: /공개 상품 #/ }).click();
        expect((await publicImage).headers()["content-type"]).toBe("image/png");
        const rendered = page.getByAltText("관리자 이미지 승인", { exact: true });
        await expect(rendered).toHaveAttribute("src", /^blob:/);
        await expect.poll(() => rendered.evaluate((image: HTMLImageElement) =>
            image.complete && image.naturalWidth > 0)).toBe(true);
    } finally {
        await setDeliveryFailure(request, interruptedFixture, false);
    }
});

async function switchAccount(page: Page, account: Account, url: string) {
    const signedOut = page.waitForResponse(response => new URL(response.url()).pathname === "/api/auth/logout");
    await button(page, "로그아웃").click();
    expect((await signedOut).ok()).toBe(true);
    await login(page, account, url);
}

for (const image of [false, true]) {
    test(`a real delayed ${image ? 202 : 200} cannot finish in a different browser account`, async ({ page, request }) => {
        test.setTimeout(80000);
        const fixture = await create(request, image ? "지연 승인 작업 검증" : "지연 카탈로그 승인 검증", image, "ADMIN", image ? "E2E_ADMIN_DELAYED_202" : "E2E_ADMIN_DELAYED_200");
        const url = path + "/" + fixture.id;
        const delivery = (fail: boolean) => setDeliveryFailure(request, fixture.attachmentId, fail);
        let release!: () => void;
        let processed!: () => void;
        const held = new Promise<void>(resolve => { release = resolve; });
        const saved = new Promise<void>(resolve => { processed = resolve; });
        let writes = 0;
        try {
            if (image) await delivery(true);
            await login(page, "ADMIN", url);
            await prepareApproval(page, image);
            const writePath = api + "/" + fixture.id + (image ? "/image-approvals" : "/approvals");
            await page.route(`**${writePath}`, async route => {
                writes++;
                const response = await route.fetch();
                expect(response.status()).toBe(image ? 202 : 200);
                processed();
                await held;
                await route.fulfill({ response }).catch(() => {});
            });
            await button(page, "검수 작업 확정").evaluate((node: HTMLButtonElement) => { node.click(); node.click(); });
            await saved;
            await switchAccount(page, image ? "OTHER_ADMIN" : "SECOND", url);
            if (image) {
                await expect(page.getByText("DELIVERY_PUT_IO", { exact: true })).toBeVisible({ timeout: 15000 });
                await expect(button(page, "승격 작업 재시도")).toHaveCount(0);
                await button(page, "승격 작업 중단").click();
                await button(page, "검수 작업 확정").click();
                await expect(page.getByText("CANCELLED_BY_ADMIN", { exact: true })).toBeVisible();
                await expect(heading(page, "승인 영수증")).toHaveCount(0);
            } else {
                await expect(page.getByRole("alert").filter({ hasText: "관리자 권한이 필요합니다." })).toBeVisible();
                await expect(heading(page, "지연 카탈로그 승인 검증")).toHaveCount(0);
            }
            release();
            expect(writes).toBe(1);
            await expect(page.getByText("이미지 승인 작업이 접수되었습니다.")).toHaveCount(0);
            if (!image) await expect(page.getByText("검수 요청을 처리했습니다.")).toHaveCount(0);
        } finally {
            release();
            if (image) await delivery(false);
        }
    });
}

test("actual expired JWT denial already on the wire is not replayed across accounts", async ({ page, context, request }) => {
    test.setTimeout(145000);
    const fixture = await create(request, "만료 관리자 승인 검증", false, "ADMIN", "E2E_ADMIN_EXPIRED_401");
    const url = path + "/" + fixture.id;
    const initialAccess = page.waitForRequest(req => new URL(req.url()).pathname === api + "/access");
    await login(page, "ADMIN", url);
    const expired = (await initialAccess).headers().authorization;
    expect(!!expired).toBe(true);
    await prepareApproval(page, false);
    await expect.poll(async () => (await context.request.get(api + "/access", {
        headers: { Authorization: expired },
    })).status(), { timeout: 75000, intervals: [1000, 2000] }).toBe(401);
    let release!: () => void;
    let signal!: () => void;
    const held = new Promise<void>(resolve => { release = resolve; });
    const denied = new Promise<void>(resolve => { signal = resolve; });
    let attempts = 0;
    await page.route(`**${api}/${fixture.id}/approvals`, async route => {
        attempts++;
        // Periodic access checks can refresh the tab. Present the captured JWT to exercise a real server expiry.
        const response = await route.fetch({ headers: { ...route.request().headers(), authorization: expired } });
        expect(response.status()).toBe(401);
        signal();
        await held;
        await route.fulfill({ response }).catch(() => {});
    });
    try {
        await button(page, "검수 작업 확정").click();
        await denied;
        await switchAccount(page, "OTHER_ADMIN", url);
        release();
        await expect(heading(page, "리비전 1 검토")).toBeVisible();
        await expect(heading(page, "승인 영수증")).toHaveCount(0);
        await expect(page.getByText("검수 요청을 처리했습니다.")).toHaveCount(0);
        expect(attempts).toBe(1);
    } finally { release(); }
});

test("actual permission recheck never opens private queries before a current 204", async ({ page, request }) => {
    test.setTimeout(95000);
    const fixture = await create(request, "권한 재확인 경쟁 검증", false, "ADMIN");
    const url = path + "/" + fixture.id;
    const editor = await bearer(request, "ADMIN");
    expect((await request.post(`${api}/${fixture.id}/revisions`, {
        headers: editor, data: { expectedVersion: 0, reason: "비교 선택 검증용 수정", data: fixture.data },
    })).status()).toBe(201);
    const gates: { status: number; entered: (time: number) => void; ready: Promise<void> }[] = [];
    const releases: (() => void)[] = [];
    function hold(status: number) {
        let entered!: (time: number) => void;
        let release!: () => void;
        const started = new Promise<number>(resolve => { entered = resolve; });
        const ready = new Promise<void>(resolve => { release = resolve; });
        releases.push(release);
        gates.push({ status, entered, ready });
        return { started, release };
    }
    await page.clock.install();
    await page.route(`**${api}/access`, async route => {
        const gate = gates.shift();
        if (!gate) return route.continue();
        const response = await route.fetch();
        expect(response.status()).toBe(gate.status);
        gate.entered(Date.now());
        await gate.ready;
        await route.fulfill({ response }).catch(() => {});
    });
    let privateReads = 0;
    let accessRequests = 0;
    page.on("request", outgoing => {
        const pathname = new URL(outgoing.url()).pathname;
        if (pathname.startsWith(api + "/" + fixture.id)) privateReads++;
        if (pathname === api + "/access") accessRequests++;
    });
    const check = button(page, "관리자 권한 다시 확인");
    const accessError = page.getByRole("alert").filter({ hasText: "현재 계정에 이 작업의 관리자 권한이 없습니다." });
    const detail = heading(page, "리비전 2 검토");
    async function revoke() {
        const headers = await bearer(request, "ADMIN");
        expect((await request.post("/api/admin/e2e-revoke", { headers })).status()).toBe(204);
    }
    async function restore() {
        const headers = await bearer(request, "OTHER_ADMIN");
        expect((await request.post("/api/admin/e2e-restore-admin", { headers })).status()).toBe(204);
    }
    try {
        const initial = hold(204);
        await login(page, "ADMIN", url);
        await initial.started;
        expect(privateReads).toBe(0);
        await expect(detail).toHaveCount(0);
        initial.release();
        await expect(detail).toBeVisible();
        const compare = page.getByLabel("비교할 리비전");
        await compare.selectOption("2");
        await button(page, "관리자 리비전 수정").click();
        const reason = page.getByLabel("관리자 수정 사유");
        await reason.fill("백그라운드 검사 동안 보존");
        const heartbeat = hold(204);
        await page.clock.fastForward(15100);
        await heartbeat.started;
        await expect(reason).toHaveValue("백그라운드 검사 동안 보존");
        const heartbeatResponse = page.waitForResponse(response => new URL(response.url()).pathname === api + "/access" && response.status() === 204);
        heartbeat.release();
        await heartbeatResponse;
        await expect(reason).toHaveValue("백그라운드 검사 동안 보존");
        await expect(compare).toHaveValue("2");

        await revoke();
        const forbidden = page.waitForResponse(response => new URL(response.url()).pathname.endsWith("/duplicates") && response.status() === 403);
        await button(page, "중복 후보 확인").click();
        await forbidden;
        await expect(accessError).toBeVisible();
        const deniedReads = privateReads;
        const beforeRecheck = accessRequests;
        const denied = hold(403);
        await check.evaluate((node: HTMLButtonElement) => { node.click(); node.click(); });
        const start = await denied.started;
        // Hold the real 403 past the independent QA reproduction window.
        await new Promise(resolve => setTimeout(resolve, 750));
        expect(Date.now() - start).toBeGreaterThanOrEqual(700);
        expect(privateReads).toBe(deniedReads);
        expect(accessRequests).toBe(beforeRecheck + 1);
        await expect(detail).toHaveCount(0);
        await expect(check).toHaveCount(0);
        denied.release();
        await expect(accessError).toBeVisible();
        expect(privateReads).toBe(deniedReads);

        await restore();
        const restored = hold(204);
        await check.click();
        await restored.started;
        expect(privateReads).toBe(deniedReads);
        restored.release();
        await expect(detail).toBeVisible();
        await expect(reason).toHaveCount(0);

        await revoke();
        await button(page, "중복 후보 확인").click();
        await expect(accessError).toBeVisible();
        await restore();
        const stale = hold(204);
        await check.click();
        await stale.started;
        const previousReads = privateReads;
        await switchAccount(page, "SECOND", url);
        stale.release();
        await expect(page.getByRole("alert").filter({ hasText: "관리자 권한이 필요합니다." })).toBeVisible();
        await expect(detail).toHaveCount(0);
        expect(privateReads).toBe(previousReads);
    } finally {
        releases.forEach(release => release());
    }
});

test("preview format errors and resolved approval warnings follow the current UI state", async ({ page, request }) => {
    test.setTimeout(85000);
    const fixture = await create(request, "관리자 미리보기 경계", "jpeg", "OTHER_ADMIN");
    await page.addInitScript(() => {
        const create = URL.createObjectURL;
        URL.createObjectURL = function(blob) {
            document.documentElement.dataset.adminBlobCreated = "true";
            return create.call(URL, blob);
        };
    });
    await login(page, "ADMIN", path + "/" + fixture.id);
    const image = page.getByAltText("관리자용 비공개 제보 이미지");
    const preview = `**${api}/${fixture.id}/attachments/${fixture.attachmentId}`;
    for (const mime of ["image/svg+xml", "application/octet-stream"]) {
        await page.route(preview, route => route.fulfill({ contentType: mime, body: "<svg xmlns='http://www.w3.org/2000/svg'/>" }));
        await button(page, "비공개 이미지 미리보기").click();
        await expect(page.getByRole("alert").filter({ hasText: "이미지 형식을 확인할 수 없습니다." })).toBeVisible();
        await expect(image).toHaveCount(0);
        expect(await page.locator("html").getAttribute("data-admin-blob-created")).toBeNull();
        await button(page, "미리보기 닫기").click();
        await page.unroute(preview);
    }
    await button(page, "비공개 이미지 미리보기").click();
    await expect(image).toHaveAttribute("src", /^blob:/);
    await expect.poll(() => image.evaluate((element: HTMLImageElement) => element.naturalWidth)).toBeGreaterThan(0);

    await prepareApproval(page, true);
    await button(page, "확인 닫기").click();
    const from = page.getByLabel("권리 시작 (UTC)", { exact: true });
    await from.fill("2099-01-01T00:00");
    await button(page, "확인 화면 열기").click();
    const dateError = page.getByText("권리가 현재 유효하도록 UTC 시작과 종료 시각을 확인해 주세요.");
    await expect(dateError).toBeVisible();
    await from.fill("2020-01-02T00:00");
    await button(page, "확인 화면 열기").click();
    await expect(dateError).toHaveCount(0);

    await page.route(`**${api}/${fixture.id}/image-approvals`, async route => {
        const response = await route.fetch();
        expect(response.status()).toBe(202);
        await route.abort();
    });
    await button(page, "검수 작업 확정").click();
    await expect(heading(page, "승인 영수증")).toBeVisible({ timeout: 18000 });
    await expect(page.getByText("서버에 연결할 수 없습니다.", { exact: false })).toHaveCount(0);
});

test("shared cookie change discards a delayed image and current DB role revocation clears private state", async ({ page, context, request }) => {
    test.setTimeout(75000);
    const fixture = await create(request, "관리 권한 전환 검증", true, "OTHER_ADMIN");
    const route = path + "/" + fixture.id;
    await login(page, "ADMIN", route);
    await expect(heading(page, "리비전 1 검토")).toBeVisible();
    let release!: () => void;
    let captured!: () => void;
    const held = new Promise<void>(resolve => { release = resolve; });
    const capturedRead = new Promise<void>(resolve => { captured = resolve; });
    await page.route(`**${api}/${fixture.id}/attachments/${fixture.attachmentId}`, async intercepted => {
        const response = await intercepted.fetch();
        expect(response.status()).toBe(200);
        captured();
        await held;
        await intercepted.fulfill({ response }).catch(() => {});
    });
    try {
        await button(page, "비공개 이미지 미리보기").click();
        await capturedRead;
        const otherTab = await context.newPage();
        await login(otherTab, "OTHER_ADMIN", path);
        await expect(page.getByText("관리자 화면은 로그인이 필요합니다.")).toBeVisible();
        release();
        await expect(heading(page, "관리 권한 전환 검증")).toHaveCount(0);
        await expect(page.getByAltText("관리자용 비공개 제보 이미지")).toHaveCount(0);
        await otherTab.close();
    } finally { release(); }

    await page.unrouteAll();
    const toggle = (fail: boolean) => setDeliveryFailure(request, fixture.attachmentId, fail);
    try {
        await toggle(true);
        await login(page, "OTHER_ADMIN", route);
        await prepareApproval(page, true);
        await button(page, "검수 작업 확정").click();
        await expect(page.getByText("DELIVERY_PUT_IO", { exact: true })).toBeVisible({ timeout: 15000 });
        await button(page, "비공개 이미지 미리보기").click();
        const image = page.getByAltText("관리자용 비공개 제보 이미지");
        await expect(image).toHaveAttribute("src", /^blob:/);
        const blob = await image.getAttribute("src");
        let polls = 0;
        page.on("request", outgoing => {
            if (outgoing.method() === "GET" && new URL(outgoing.url()).pathname.startsWith(api + "/" + fixture.id + "/approval-job/")) polls++;
        });
        await expect.poll(() => polls, { timeout: 12000 }).toBeGreaterThan(0);
        const headers = await bearer(request, "OTHER_ADMIN");
        expect((await request.post("/api/admin/e2e-revoke", { headers })).status()).toBe(204);
        await expect(page.getByRole("alert").filter({ hasText: "현재 계정에 이 작업의 관리자 권한이 없습니다." })).toBeVisible({ timeout: 20000 });
        await expect(image).toHaveCount(0);
        expect(await page.evaluate(async url => {
            try { await fetch(url!); return false; } catch { return true; }
        }, blob)).toBe(true);
        const afterDenial = polls;
        // Advance the page clock across another job interval. The private query has been unmounted.
        await page.clock.install();
        await page.clock.fastForward(6000);
        expect(polls).toBe(afterDenial);
    } finally { await toggle(false); }
});
