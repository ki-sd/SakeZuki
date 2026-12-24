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
    origin: "ADMIN_CREATE" | "ADMIN_EDIT" | "SUBMISSION_APPROVAL";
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
