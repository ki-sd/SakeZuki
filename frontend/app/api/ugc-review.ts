import api from "./axios";

const admin = "/admin/sake-submissions";
const user = "/user/sake-submissions";
const imagePath = (id: string) => admin + "/" + encodeURIComponent(id) + "/review-image";
const licensePath = (id: string) => user + "/" + encodeURIComponent(id) + "/material-licenses";

export type Material = "INFORMATION" | "IMAGE";
export type License = { policy: string; acceptedAt: string; expiresAt: string | null; scope: number };
export type LicenseStatus = { information: License | null; image: License | null; imageEdit: License | null };
export type MaterialPolicy = { enabled: boolean; policyVersion: string | null;
    terms: { information: string; image: string; development: boolean } | null };
export type OwnerLicenses = { revision: number; version: number; sourceAsset: string | null; writable: boolean; licenses: LicenseStatus };
export type ReviewImage = { revision: number; version: number; userAttachment: string | null; selectedAsset: string | null;
    enabled: boolean; policyVersion: string; independentSelection: boolean; editableSelection: boolean; licenses: LicenseStatus; pendingRightsTarget?: RightsTarget | null };
export type PixelCrop = { x: number; y: number; width: number; height: number };
export type Edit = { expectedVersion: number; sourceAsset?: string; rotation: number; crop?: PixelCrop; reason: string };
export type Preview = { asset: string; sha256: string; transformVersion: string };
export type Choice = "SELECT" | "KEEP" | "EXCLUDE";
export type RightsTarget = { sakeNo: number | null; asset: string; root: string; publiclyAvailable: boolean; rootStopped: boolean };
export type StopReason = "RIGHTS" | "PRIVACY" | "REPORT";

export async function readMaterialPolicy(signal: AbortSignal, adminView = false) {
    return (await api.get<MaterialPolicy>((adminView ? admin : user) + "/material-policy", {signal})).data;
}
export async function readOwnerLicenses(id: string, signal: AbortSignal) {
    return (await api.get<OwnerLicenses>(licensePath(id), {signal})).data;
}
export async function acceptMaterial(id: string, expectedVersion: number, policyVersion: string, material: Material,
                                     sourceAsset?: string, signal?: AbortSignal) {
    return (await api.post<License>(licensePath(id), {expectedVersion,policyVersion,material,sourceAsset,accepted:true}, {signal})).data;
}
export async function readReviewImage(id: string, signal: AbortSignal) {
    return (await api.get<ReviewImage>(imagePath(id), {signal})).data;
}
export async function stageReviewImage(id: string, edit: Edit, key: string, file: File | null, signal: AbortSignal) {
    const headers = {"Idempotency-Key": key};
    if (!file) return (await api.post<Preview>(imagePath(id)+"/edits",edit,{headers,signal})).data;
    const form = new FormData();
    form.set("file",file);
    form.set("edit",JSON.stringify(edit));
    return (await api.post<Preview>(imagePath(id)+"/uploads",form,{headers,signal,timeout:90000})).data;
}
export async function readReviewPreview(id: string, asset: string, signal: AbortSignal, expected?: string) {
    const {data,headers} = await api.get<Blob>(imagePath(id)+"/edits/"+encodeURIComponent(asset), {signal,responseType:"blob"});
    const sha256: unknown = headers["x-image-sha256"];
    if (data.type!=="image/jpeg" || typeof sha256!=="string" || !/^[a-f0-9]{64}$/.test(sha256)
        || (expected!==undefined && expected!==sha256)) throw new Error("서버 이미지의 확인값이 일치하지 않습니다.");
    const digest = await crypto.subtle.digest("SHA-256",await data.arrayBuffer());
    const hash = Array.from(new Uint8Array(digest),byte => byte.toString(16).padStart(2,"0")).join("");
    if (hash!==sha256) throw new Error("서버 이미지 바이트가 확인값과 일치하지 않습니다.");
    return {blob:data,sha256};
}
export async function chooseReviewImage(id: string, expectedVersion: number, mode: Choice, reason: string,
                                       asset: string | undefined, signal: AbortSignal) {
    await api.post(imagePath(id)+"/selection",{expectedVersion,mode,reason,asset},{signal});
}
export async function readRightsTargets(sakeNo: string, signal: AbortSignal) {
    return (await api.get<RightsTarget[]>(admin+"/image-rights/targets",{params:{sakeNo},signal})).data;
}
export async function stopImageRights(target: RightsTarget, scope: "link" | "root", reason: StopReason, signal: AbortSignal) {
    await api.post(admin+"/image-rights/stop",{asset:target.asset,sakeNo:scope==="link" ? target.sakeNo : undefined,reason},{signal});
}
