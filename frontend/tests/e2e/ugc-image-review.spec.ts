import {createHash} from "node:crypto";
import {expect, test, type Page} from "@playwright/test";
import sharp from "sharp";

const id="08bb95d2-4d2b-4be0-a197-0a47a615eb2d";
const attachment="985ffc16-bd28-4c61-b795-24fe130314c1";
const asset="071a6700-f59f-4935-b985-046dfbead984";
const admin="/api/admin/sake-submissions";
const owner="/api/user/sake-submissions";
const review=admin+"/"+id+"/review-image";
const now="2026-01-02T09:00:00";
const policyVersion="ugc-dev-v1";
const none={information:null,image:null,imageEdit:null};
const license={policy:policyVersion,acceptedAt:now,expiresAt:null,scope:55};
const data={sake:{ja:"雪灯り 純米",ko:"유키아카리 준마이"},brewery:{existingNo:1},sakeMeter:{min:0,max:2},capacityMl:720,
    attachmentId:attachment,imageConsent:true,imageRights:"합성 이미지 사용 근거"};
const brewery={names:{ja:"雪灯り酒造",ko:"유키아카리 주조"},proposed:false};
const original={number:1,parent:null,authorNo:7,authorRole:"USER",kind:"INITIAL",schemaVersion:1,data,createdAt:now,brewery,brand:null,
    attachment:{id:attachment,status:"READY",previewUrl:"private",stagingState:"READY",rightsState:null}};
const button=(page:Page,name:string)=>page.getByRole("button",{name,exact:true});

async function session(page:Page,role="ADMIN",enabled=true) {
    await page.route("**/api/auth/csrf",route=>route.fulfill({json:{token:"fixture-csrf",headerName:"X-CSRF-TOKEN"}}));
    await page.route("**/api/auth/refresh",route=>route.fulfill({json:{accessToken:"fixture"}}));
    await page.route("**/api/user/me",route=>route.fulfill({json:{memberNo:7,email:null,roles:["ROLE_"+role]}}));
    await page.route("**/api/user/onboarding",route=>route.fulfill({json:{stage:"OPTIONAL",version:0}}));
    await page.route("**"+admin+"/access",route=>route.fulfill({status:role==="ADMIN" ? 204 : 403}));
    await page.route("**/sake-submissions/material-policy",route=>route.fulfill({json:{
        enabled,policyVersion,terms:{development:true,information:"제보 정보의 저장·복제·공개와 정정에 동의합니다.",
            image:"첨부 이미지의 저장·복제·공개와 편집에 동의합니다."},
    }}));
}

async function synthetic() {
    const product=Buffer.from('<svg width="640" height="420" xmlns="http://www.w3.org/2000/svg"><rect width="640" height="420" fill="#ede7da"/><path fill="#265449" d="M281 45h78v96l34 42v188a17 17 0 0 1-17 17H264a17 17 0 0 1-17-17V183l34-42z"/><rect x="264" y="212" width="113" height="127" rx="3" fill="#f7e9c8"/><text x="320" y="267" text-anchor="middle" fill="#284035" font-family="serif" font-size="19">YUKI</text><text x="320" y="297" text-anchor="middle" fill="#284035" font-family="serif" font-size="12">JUNMAI</text><rect x="283" y="46" width="74" height="33" fill="#383a30"/></svg>');
    const upload=await sharp(product).rotate(270).withMetadata({orientation:6}).jpeg().toBuffer();
    const output=await sharp(product).extract({left:220,top:15,width:200,height:390})
        .resize(800,1200,{fit:"contain",background:"#ffffff",withoutEnlargement:true}).jpeg().toBuffer();
    return {upload,output,sha:createHash("sha256").update(output).digest("hex")};
}

async function adminReview(page:Page,enabled=true) {
    await session(page,"ADMIN",enabled);
    const {upload,output,sha}=await synthetic();
    let version=0;
    let selected:string|null=null;
    let queued=false;
    let needsReview=false;
    const edits:{key:string|undefined;body:string|null}[]=[];
    await page.route("**"+admin+"/"+id,route=>route.fulfill({json:{
        submission:{id,owner:7,status:"PENDING",version,revision:version+1,nameJa:data.sake.ja,nameKo:data.sake.ko,createdAt:now,updatedAt:now,
            brewery,brand:null,hasAttachment:true,approvalJob:queued ? {id:12,state:needsReview ? "REQUIRES_REVIEW" : "QUEUED",active:!needsReview,attempts:0,failureCode:null}:null},
        original,current:{...original,number:version+1,parent:version||null,kind:version ? "ADMIN_REVISION" : "INITIAL"},previous:[],events:[],approval:null,
    }}));
    await page.route("**"+review,route=>route.fulfill({json:{enabled,revision:version+1,version,userAttachment:attachment,selectedAsset:selected,
        independentSelection:!!selected,editableSelection:!!selected,policyVersion,licenses:{information:license,image:license,imageEdit:license}}}));
    await page.route("**"+admin+"/"+id+"/duplicates",route=>route.fulfill({json:{version,currentRevision:version+1,limit:20,sourcesTruncated:false,
        candidates:[],submittedCapacityMl:720,submittedVariant:null,unavailableCatalogFields:[]}}));
    await page.route("**"+review+"/uploads",route=>{
        const request=route.request();
        const form=request.postDataBuffer()?.toString("utf8") ?? "";
        const body=form.split('name="edit"')[1]?.split("\r\n\r\n")[1]?.split("\r\n")[0] ?? null;
        edits.push({key:request.headers()["idempotency-key"],body});
        return edits.length===1 ? route.abort() : route.fulfill({json:{asset,sha256:sha,transformVersion:"image-v3"}});
    });
    await page.route("**"+review+"/edits/"+asset,route=>route.fulfill({body:output,headers:{"Content-Type":"image/jpeg","X-Image-SHA256":sha}}));
    await page.route("**"+review+"/selection",route=>{
        expect(route.request().postDataJSON()).toEqual({expectedVersion:version,mode:"SELECT",reason:"레이블과 병 전체 확인",asset});
        selected=asset;version++;
        return route.fulfill({json:{id,version,currentRevision:version+1,status:"PENDING"}});
    });
    await page.route("**"+admin+"/"+id+"/image-approvals",route=>{
        expect(route.request().postDataJSON()).toMatchObject({expectedVersion:version,revisionNo:version+1,attachmentId:asset,
            rights:{evidence:"출처 합성 제품 사진 / 권리 근거 검수용으로 제작한 사진"}});
        queued=true;
        return route.fulfill({status:202,json:{state:"QUEUED"}});
    });
    await page.route("**"+admin+"/"+id+"/approval-job/12",route=>route.fulfill({json:{id:12,assetId:asset,revisionNo:version+1,
        state:needsReview ? "REQUIRES_REVIEW" : "QUEUED",attempts:0,failureCode:needsReview ? "INFORMATION_LICENSE_REQUIRED" : null,
        currentGrant:false,requestedByCurrentAdmin:true,activePublicReference:false,approval:null}}));
    return {edits,upload,requireReview:()=>{needsReview=true;}};
}

test("oriented crop, retry, server preview identity and selected-asset approval at 1440px",async ({page},info)=>{
    const fixture=await adminReview(page);
    await page.setViewportSize({width:1440,height:1050});
    await page.goto("/admin/submissions/"+id);
    await page.getByLabel("교체 이미지 (JPEG·PNG, 최대 10MiB)").setInputFiles({name:"synthetic-exif.jpg",mimeType:"image/jpeg",buffer:fixture.upload});
    await expect(page.getByText("회전한 편집 원본 · 640 × 420 px")).toBeVisible();
    await button(page,"오른쪽 90°").click();
    await expect(page.getByText("회전한 편집 원본 · 420 × 640 px")).toBeVisible();
    const width=page.getByRole("spinbutton",{name:"너비",exact:true});
    await width.fill("350");
    await page.getByLabel("이미지 변경 사유").fill("레이블과 병 전체 확인");
    await button(page,"서버 미리보기 생성").click();
    await button(page,"같은 편집 요청 다시 확인").click();
    const preview=page.getByRole("img",{name:"편집한 서버 미리보기"});
    await expect(preview).toBeVisible();
    await expect.poll(()=>preview.evaluate(img=>(img as HTMLImageElement).naturalWidth)).toBe(800);
    expect(fixture.edits[0]).toEqual(fixture.edits[1]);
    expect(JSON.parse(fixture.edits[1].body!)).toMatchObject({expectedVersion:0,rotation:90,crop:{x:0,y:0,width:350,height:640}});
    const url=await preview.getAttribute("src");
    await button(page,"왼쪽 90°").click();
    await expect(preview).toHaveCount(0);
    await expect.poll(()=>page.evaluate(async href=>fetch(href!).then(()=>true,()=>false),url)).toBe(false);
    await button(page,"서버 미리보기 생성").click();
    await expect(preview).toBeVisible();
    expect(fixture.edits[2].key).not.toBe(fixture.edits[1].key);
    expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(1440);
    await page.getByRole("heading",{name:"이미지 편집과 선택"}).evaluate(element=>element.scrollIntoView({block:"start"}));
    for (const width of [1440,768,390]) {
        await page.setViewportSize({width,height:950});
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
        await page.getByRole("heading",{name:"이미지 편집과 선택"}).evaluate(element=>element.scrollIntoView({block:"start"}));
        await page.screenshot({path:info.outputPath(`ugc-review-${width}.png`)});
    }
    await page.setViewportSize({width:1440,height:1050});
    await page.getByLabel("병과 라벨 전체가 보이는지 확인했습니다.").check();
    await button(page,"중복 후보 확인").click();
    await button(page,"이 이미지 선택").click();
    await expect(page.getByRole("heading",{name:"리비전 2 검토"})).toBeVisible();
    const editor=page.getByRole("region",{name:"이미지 편집과 선택"});
    await expect(editor.getByLabel("이미지 변경 사유")).toHaveValue("");
    await expect(preview).toHaveCount(0);
    await editor.getByLabel("교체 이미지 (JPEG·PNG, 최대 10MiB)").setInputFiles({
        name:"synthetic-exif.jpg",mimeType:"image/jpeg",buffer:fixture.upload,
    });
    await editor.getByLabel("이미지 변경 사유").fill("레이블과 병 전체 확인");
    await button(page,"서버 미리보기 생성").click();
    await expect(preview).toBeVisible();
    expect(fixture.edits[3].key).not.toBe(fixture.edits[2].key);
    expect(JSON.parse(fixture.edits[3].body!)).toMatchObject({expectedVersion:1,rotation:0});
    await expect(button(page,"중복 후보 확인")).toBeVisible();
    await expect(button(page,"이미지 포함 승인")).toBeDisabled();
    await page.getByLabel("이 서버 이미지에서 병 전체와 라벨을 확인했습니다.").check();
    await button(page,"이미지 포함 승인").click();
    const duplicates=page.getByLabel("중복 후보와 상품 동일성을 검토했습니다.");
    await expect(duplicates).toBeDisabled();
    await button(page,"중복 후보 확인").click();
    await duplicates.check();
    await page.getByLabel("처리 사유").fill("검수 결과 승인");
    await page.getByLabel("공개 웹 이용 권리를 확보했습니다.").check();
    await page.getByLabel("교체 이미지 출처").fill("합성 제품 사진");
    await page.getByLabel("권리 근거",{exact:true}).fill("검수용으로 제작한 사진");
    await page.getByLabel("권리 시작 (UTC)",{exact:true}).fill("2020-01-02T00:00");
    await button(page,"확인 화면 열기").click();
    await expect(page.getByText("승인 이미지 "+asset,{exact:false})).toBeVisible();
    fixture.requireReview();
    await button(page,"검수 작업 확정").click();
    await expect(page.getByText("이미지 승인 작업이 접수되었습니다.")).toBeVisible();
    await expect(page.getByText("INFORMATION_LICENSE_REQUIRED",{exact:true})).toBeVisible();
    await expect(page.getByRole("heading",{name:"승인 영수증"})).toHaveCount(0);
});

test.describe("390px crop",()=>{
    test.use({viewport:{width:390,height:920},hasTouch:true,isMobile:true});
    test("touch and keyboard resize, delayed response isolation",async ({page},info)=>{
        const fixture=await adminReview(page);
        await page.goto("/admin/submissions/"+id);
        await page.getByLabel("교체 이미지 (JPEG·PNG, 최대 10MiB)").setInputFiles({name:"synthetic-exif.jpg",mimeType:"image/jpeg",buffer:fixture.upload});
        const width=page.getByRole("spinbutton",{name:"너비",exact:true});
        await expect(width).toHaveValue("640");
        const handle=page.getByLabel("오른쪽 아래 크기 조절",{exact:true});
        await handle.scrollIntoViewIfNeeded();
        const box=(await handle.boundingBox())!;
        const x=box.x+box.width/2,y=box.y+box.height/2;
        const device=await page.context().newCDPSession(page);
        await device.send("Input.dispatchTouchEvent",{type:"touchStart",touchPoints:[{x,y}]});
        await device.send("Input.dispatchTouchEvent",{type:"touchMove",touchPoints:[{x:x-55,y:y-40}]});
        await device.send("Input.dispatchTouchEvent",{type:"touchEnd",touchPoints:[]});
        await expect(width).not.toHaveValue("640");
        await width.fill("500");
        await width.press("ArrowDown");
        await expect(width).toHaveValue("499");
        await page.getByLabel("이미지 변경 사유").fill("모바일 크롭 확인");
        let delayed=0;
        await page.route("**"+review+"/uploads",async route=>{
            delayed++;
            if (delayed===1) await new Promise(resolve=>setTimeout(resolve,500));
            const {sha}=await synthetic();
            await route.fulfill({json:{asset,sha256:sha,transformVersion:"image-v3"}}).catch(()=>{});
        });
        await button(page,"서버 미리보기 생성").click();
        await expect.poll(()=>delayed).toBe(1);
        await button(page,"왼쪽 90°").click();
        await expect(page.getByText("회전한 편집 원본 · 420 × 640 px")).toBeVisible();
        await expect(page.getByRole("img",{name:"편집한 서버 미리보기"})).toHaveCount(0);
        await button(page,"오른쪽 90°").click();
        await width.fill("520");
        await button(page,"서버 미리보기 생성").click();
        await expect(page.getByRole("img",{name:"편집한 서버 미리보기"})).toBeVisible();
        expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
        await page.getByRole("region",{name:"이미지 편집과 선택"}).screenshot({path:info.outputPath("admin-edit-390.png")});
    });
});

test("feature off preserves legacy approval and hides extension",async ({page})=>{
    await adminReview(page,false);
    await page.goto("/admin/submissions/"+id);
    await expect(button(page,"이미지 포함 승인")).toBeEnabled();
    await expect(page.getByRole("heading",{name:"이미지 편집과 선택"})).toHaveCount(0);
});

test("revoked admin access removes a verified Blob and abandons the edit",async ({page})=>{
    const fixture=await adminReview(page);
    await page.goto("/admin/submissions/"+id);
    await page.getByLabel("교체 이미지 (JPEG·PNG, 최대 10MiB)").setInputFiles({name:"synthetic-exif.jpg",mimeType:"image/jpeg",buffer:fixture.upload});
    await page.getByLabel("이미지 변경 사유").fill("권한 변경 확인");
    await button(page,"서버 미리보기 생성").click();
    await button(page,"같은 편집 요청 다시 확인").click();
    const preview=page.getByRole("img",{name:"편집한 서버 미리보기"});
    await expect(preview).toBeVisible();
    const url=await preview.getAttribute("src");
    await page.route("**"+review+"/selection",route=>route.fulfill({status:403}));
    await page.getByLabel("병과 라벨 전체가 보이는지 확인했습니다.").check();
    await button(page,"이 이미지 선택").click();
    await expect(page.getByText("현재 계정에 이 작업의 관리자 권한이 없습니다.")).toBeVisible();
    await expect(preview).toHaveCount(0);
    await expect.poll(()=>page.evaluate(async href=>fetch(href!).then(()=>true,()=>false),url)).toBe(false);
});

test("submitted materials can be accepted independently and after a new revision",async ({page},info)=>{
    await session(page,"USER");
    const requests:string[]=[];
    let version=0;
    let infoSaved=false,imageSaved=false;
    await page.route("**"+owner+"/"+id,route=>route.fulfill({json:{
        submission:{id,status:"PENDING",version,currentRevision:version+1,createdAt:now,updatedAt:now,approvalInProgress:false,sakeNo:null,
            nameJa:data.sake.ja,nameKo:data.sake.ko},
        revisions:[{number:version+1,kind:version ? "MEMBER_REVISION" : "INITIAL",data,attachmentId:attachment,previewUrl:null,createdAt:now}],events:[],
    }}));
    await page.route("**"+owner+"/"+id+"/material-licenses",route=>{
        if (route.request().method()==="GET") return route.fulfill({json:{revision:version+1,version,sourceAsset:attachment,writable:true,
            licenses:{...none,information:infoSaved ? license : null,image:imageSaved ? license : null,imageEdit:imageSaved ? license : null}}});
        const {material,...rest}=route.request().postDataJSON();
        expect(rest).toEqual({expectedVersion:version,policyVersion,accepted:true,...(material==="IMAGE" ? {sourceAsset:attachment} : {})});
        requests.push(material);
        if (material==="IMAGE" && requests.filter(value=>value==="IMAGE").length===1) return route.fulfill({status:503});
        if (material==="IMAGE") imageSaved=true; else infoSaved=true;
        return route.fulfill({json:license});
    });
    let creates=0;
    await page.route("**"+owner,route=>{
        creates++;
        return route.fulfill({status:201,json:{id,status:"PENDING",version,currentRevision:1}});
    });
    await page.goto("/account/submissions/new");
    await page.getByLabel("사케 일본어 이름 (필수)").fill(data.sake.ja);
    await page.getByLabel("사케 한국어 이름 (필수)").fill(data.sake.ko);
    await page.getByLabel("새 양조장 제안").check();
    await page.getByLabel("양조장 일본어 이름 (필수)").fill(brewery.names.ja);
    await page.getByLabel("양조장 한국어 이름 (필수)").fill(brewery.names.ko);
    await button(page,"제보 제출").click();
    await page.waitForURL("**/account/submissions/"+id);
    const panel=page.getByRole("region",{name:"제보 자료 이용허락"});
    await expect(panel.getByRole("checkbox").first()).not.toBeChecked();
    await panel.getByLabel(/제보 정보의 저장/).check();
    await button(page,"제보 정보 이용허락 기록").click();
    await expect(panel.getByText("이용허락 기록 완료",{exact:false})).toHaveCount(1);
    await panel.getByLabel(/첨부 이미지의 저장/).check();
    await button(page,"첨부 이미지 이용허락 기록").click();
    await expect(panel.getByRole("alert")).toBeVisible();
    await button(page,"첨부 이미지 이용허락 기록").click();
    await expect(panel.getByText("이용허락 기록 완료",{exact:false})).toHaveCount(2);
    expect(requests).toEqual(["INFORMATION","IMAGE","IMAGE"]);
    expect(creates).toBe(1);
    version++;infoSaved=false;imageSaved=false;
    await page.reload();
    await expect(panel.getByRole("checkbox")).toHaveCount(2);
    await panel.scrollIntoViewIfNeeded();
    await page.screenshot({path:info.outputPath("material-licenses.png")});
});

test("product-only stop and source-wide withdrawal use distinct trusted targets",async ({page},info)=>{
    await session(page);
    let isPublic=true,rootStopped=false;
    await page.route("**"+admin+"/image-rights/targets?*",route=>{
        expect(new URL(route.request().url()).searchParams.get("sakeNo")).toBe("191");
        return route.fulfill({json:[{sakeNo:191,asset,root:attachment,publiclyAvailable:isPublic,rootStopped}]});
    });
    const stops:unknown[]=[];
    await page.route("**"+admin+"/image-rights/stop",route=>{
        const body=route.request().postDataJSON();
        stops.push(body);
        if (body.sakeNo) isPublic=false; else rootStopped=true;
        return route.fulfill({status:204});
    });
    const item = {
        no: 191, nameJa: "雪灯り 純米", nameKo: "유키아카리 준마이", breweryJa: "雪灯り酒造",
        breweryKo: "유키아카리 주조", prefecture: "北海道", sakeType: "純米酒",
        imageUrl: "/api/images/sakes/191/" + asset, publicState: "PUBLIC", sourceType: "USER_SUBMISSION",
    };
    const {output} = await synthetic();
    await page.route("**" + item.imageUrl, route => route.fulfill({contentType:"image/jpeg",body:output}));
    let listUnavailable = true;
    await page.route(url => url.pathname === "/api/admin/sakes/image-rights", route => {
        const url = new URL(route.request().url());
        if (listUnavailable) return route.fulfill({status:503});
        if (url.searchParams.get("q") === "일치 없음") {
            return route.fulfill({json: {items: [], next: null, regions: ["北海道"]}});
        }
        if (url.searchParams.has("q")) {
            expect(url.searchParams.get("q")).toBe("雪灯り");
            expect(url.searchParams.get("state")).toBe("PUBLIC");
        }
        return route.fulfill({json: {items: [item], next: null, regions: ["北海道"]}});
    });
    await page.route("**/api/admin/sakes/191/image-rights", route => route.fulfill({json: {
        item: isPublic ? item : {...item, publicState: "STOPPED", imageUrl: null},
        events: [{decision: "GRANTED", scope: "PUBLIC_WEB", policy: policyVersion,
            hasEvidence: true, occurredAt: now, validFrom: now, validUntil: null}],
    }}));
    await page.route("**/api/admin/sakes/191", route => route.fulfill({json: {sake: item, sources: [], types: []}}));
    await page.route("**/api/admin/sakes/191/image", route => route.fulfill({json: {
        enabled: true, removalEnabled: true, version: "fixture", imageUrl: item.imageUrl,
        sourceType: item.sourceType, rightsState: "PUBLIC_WEB", pending: null,
    }}));
    await page.goto("/admin/image-rights");
    const listError = page.getByRole("alert").filter({hasText:"목록을 불러오지 못했습니다"});
    await expect(listError).toBeVisible();
    listUnavailable = false;
    await listError.getByRole("button",{name:"다시 조회"}).click();
    await expect(page.getByRole("link",{name:"권리 상세"})).toBeVisible();
    await page.getByLabel("상품명 또는 양조장").fill("일치 없음");
    await button(page,"검색").click();
    await expect(page.getByText("조건에 맞는 상품이 없습니다.")).toBeVisible();
    await page.getByLabel("상품명 또는 양조장").fill("雪灯り");
    await page.getByLabel("공개 권리 상태").selectOption("PUBLIC");
    await button(page,"검색").click();
    await expect(page).toHaveURL(/state=PUBLIC/);
    for (const width of [390,768,1440]) {
        await page.setViewportSize({width,height:900});
        await expect(page.getByText("유키아카리 주조", {exact:false})).toBeVisible();
        await expect(page.getByRole("img", {name:item.nameKo})).toHaveAttribute("src", /^blob:/);
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
        await page.screenshot({path:info.outputPath(`rights-list-${width}.png`)});
    }
    await page.getByRole("link",{name:"권리 상세"}).click();
    await expect(page.getByText("권리 증빙 기록 있음",{exact:false})).toBeVisible();
    for (const width of [390,768,1440]) {
        await page.setViewportSize({width,height:900});
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
        await page.screenshot({path:info.outputPath(`rights-detail-${width}.png`)});
    }
    await page.getByRole("link",{name:"사케 수정",exact:true}).click();
    await expect(page.getByRole("tab",{name:"이미지 관리"})).toHaveAttribute("aria-selected","true");
    await expect(page.getByRole("link",{name:"이미지 공개 권리 관리",exact:true})).toBeVisible();
    for (const width of [390,768,1440]) {
        await page.setViewportSize({width,height:900});
        expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
        await page.screenshot({path:info.outputPath(`sake-image-tab-${width}.png`)});
    }
    await page.locator('a[href^="/admin/image-rights/191?"]').first().click();
    await page.getByRole("link",{name:"권리 목록"}).click();
    await expect(page.getByLabel("상품명 또는 양조장")).toHaveValue("雪灯り");
    await expect(page.getByLabel("공개 권리 상태")).toHaveValue("PUBLIC");
    await page.getByRole("link",{name:"권리 상세"}).click();
    await button(page,"이 상품에서 공개 중단").click();
    const dialog=page.getByRole("dialog");
    await expect(dialog.getByRole("button",{name:"돌아가기"})).toBeFocused();
    await dialog.getByLabel("중단 사유").selectOption("PRIVACY");
    await button(page,"공개 권리 조치 확정").click();
    await expect(button(page,"이 상품에서 공개 중단")).toBeDisabled();
    await button(page,"원천과 파생본 권리 철회").click();
    await expect(dialog.getByText("원천 "+attachment)).toBeVisible();
    await dialog.getByLabel("중단 사유").selectOption("REPORT");
    await page.screenshot({path:info.outputPath("image-rights.png")});
    await button(page,"공개 권리 조치 확정").click();
    await expect(button(page,"원천과 파생본 권리 철회")).toBeDisabled();
    await expect.poll(() => stops).toEqual([{asset,sakeNo:191,reason:"PRIVACY"},{asset,reason:"REPORT"}]);
});
