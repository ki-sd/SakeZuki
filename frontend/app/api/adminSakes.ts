import api from "./axios";

export const root = "/admin/sakes";
export type Item = {
    no: number; nameJa: string; nameKo: string | null; breweryJa: string; breweryKo: string | null;
    prefecture: string | null; sakeType: string | null; imageUrl: string | null;
};
export type Sake = Item & {
    nameKana: string | null; breweryNo: number; brandNo: number | null; brandJa: string | null; brandKo: string | null;
    rice: string | null; riceKo: string | null; yeast: string | null; yeastKo: string | null;
    sakeMeterValue: string | null; acidity: string | null; polishingRatio: string | null; alcoholPercentage: string | null;
    capacityMl: number | null; variant: string | null; hasProfile: boolean; version: string;
};
type Page = { items: Item[]; next: number | null; regions: string[]; types: string[] };
export type Product = {
    sake: Sake; types: string[]; sources: { system: string; url: string | null; status: string }[];
};

export async function listSakes(params: URLSearchParams, signal: AbortSignal) {
    return (await api.get<Page>(root, { params, signal })).data;
}
export async function readSake(id: string, signal: AbortSignal) {
    return (await api.get<Product>(root + "/" + encodeURIComponent(id), { signal })).data;
}
export async function updateSake(sake: Sake, changes: Record<string, string | null>) {
    await api.patch(root + "/" + sake.no, { version: sake.version, changes });
}

export type HistoryEntry = {
    id: number;
    actorNo: number | null;
    origin: "ADMIN_CREATE" | "ADMIN_EDIT" | "ADMIN_IMAGE" | "SUBMISSION_APPROVAL";
    submissionId: string | null;
    occurredAt: string;
    changes: Record<string, { before: string | number | null; after: string | number | null }>;
};
export async function createSake(fields: Record<string, string | null>) {
    return (await api.post<{ no: number }>(root, { fields })).data;
}
export async function readHistory(id: number, before: number | undefined, signal: AbortSignal) {
    return (await api.get<{ entries: HistoryEntry[]; next: number | null }>(root + "/" + id + "/history", {
        params: { before }, signal,
    })).data;
}

export type ImageJob = { id: string; state: "UPLOAD" | "REVIEW" | "APPROVED" | "PUBLISHED" | "REMOVED"; expired: boolean };
export type SakeImageStatus = {
    enabled: boolean; removalEnabled: boolean; version: string; imageUrl: string | null; sourceType: string | null;
    sourceUrl: string | null; rightsState: string | null; pending: ImageJob | null;
};

export async function sakeImageCapability(signal: AbortSignal) {
    return (await api.get<boolean>(root + "/image-capability", { signal })).data;
}
function imageRoot(no: number) { return root + "/" + no + "/image"; }

export async function readSakeImage(no: number, signal: AbortSignal) {
    return (await api.get<SakeImageStatus>(imageRoot(no), { signal })).data;
}

export async function startSakeImage(no: number, key: string, expectedVersion: string, sourceUrl: string) {
    return (await api.post<ImageJob>(imageRoot(no) + "/jobs", { expectedVersion, sourceUrl },
        { headers: { "Idempotency-Key": key } })).data;
}

export async function uploadSakeImage(id: string, file: File) {
    const data = new FormData();
    data.append("file", file);
    return (await api.post<ImageJob>(`/admin/sake-submissions/${id}/review-image/uploads`, data, {
        headers: { "Idempotency-Key": id, "X-Image-Target": "SAKE" },
    })).data;
}
export async function previewSakeImage(no: number, id: string, signal: AbortSignal) {
    return (await api.get<Blob>(imageRoot(no) + "/jobs/" + id + "/preview", { signal, responseType: "blob" })).data;
}
export async function approveSakeImage(no: number, id: string, evidence: string, validFrom: string, validUntil: string | null) {
    return (await api.post<ImageJob>(imageRoot(no) + "/jobs/" + id + "/approval",
        { decision: "GRANTED", scope: "PUBLIC_WEB", evidence, validFrom, validUntil })).data;
}
export async function retrySakeImage(no: number, id: string) {
    return (await api.post<ImageJob>(imageRoot(no) + "/jobs/" + id + "/retry")).data;
}
export async function cancelSakeImage(no: number, id: string) {
    await api.delete(imageRoot(no) + "/jobs/" + id);
}
export async function removeSakeImage(no: number, key: string, expectedVersion: string, reason: string) {
    await api.post(imageRoot(no) + "/remove", { expectedVersion, reason },
        { headers: { "Idempotency-Key": key } });
}

export const rightsRoot = "/admin/image-rights";
export const rightsStates = {
    PUBLIC: "공개 허용", STOPPED: "공개 중단", NOT_PUBLIC: "공개 요건 미충족",
    PRIVATE: "비공개 자산", UNKNOWN: "권리 정보 없음", NONE: "이미지 없음",
} as const;
export const imageSources = {
    ADMIN: "관리자 등록", USER_SUBMISSION: "회원 제보", BREWERY_OFFICIAL: "양조장 공식",
    SAKE_GUIDE: "Sake Guide", LEGACY: "기존 카탈로그", NONE: "출처 없음",
} as const;
export type RightsItem = Item & { publicState: keyof typeof rightsStates; sourceType: keyof typeof imageSources };
export type RightsDetail = {
    item: RightsItem; sourceHost: string | null;
    events: { decision: string; scope: string; policy: string | null; reason: string | null; hasEvidence: boolean;
        occurredAt: string; validFrom: string | null; validUntil: string | null }[];
};

export async function listImageRights(params: URLSearchParams, signal: AbortSignal) {
    return (await api.get<Omit<Page, "types" | "items"> & { items: RightsItem[] }>(
        root + "/image-rights", { params, signal })).data;
}

export async function readImageRights(no: string, signal: AbortSignal) {
    return (await api.get<RightsDetail>(root + "/" + encodeURIComponent(no) + "/image-rights", { signal })).data;
}
