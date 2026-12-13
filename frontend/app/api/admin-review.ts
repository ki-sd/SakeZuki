import axios from "axios";
import api from "./axios";
import { errorMessage } from "./auth";
import type { Status, SubmissionInput } from "./submissions";
import type { JobState } from "@/components/admin/review-state";

type Names = { ja: string | null; ko: string | null };
export type Relation = { names: Names; proposed: boolean };
export type JobSummary = { id: number; state: JobState; active: boolean; attempts: number; failureCode: string | null };
export type ReviewHead = {
    id: string; owner: number; status: Status; version: number; revision: number;
    nameJa: string | null; nameKo: string | null; createdAt: string; updatedAt: string;
    brewery: Relation | null; brand: Relation | null; hasAttachment: boolean; approvalJob: JobSummary | null;
};
export type ReviewRevision = {
    number: number; parent: number | null; authorNo: number; authorRole: string; kind: string;
    schemaVersion: number; data: SubmissionInput; createdAt: string;
    brewery: Relation | null; brand: Relation | null;
    attachment: { id: string; status: string; stagingState: string | null; rightsState: string | null; previewUrl: string | null } | null;
};
export type Approval = { sakeNo: number; revisionNo: number; actorNo: number; reason: string; approvedAt: string; includesImage: boolean };
export type ReviewDetail = {
    submission: ReviewHead; original: ReviewRevision; current: ReviewRevision; previous: ReviewRevision[];
    approval: Approval | null;
    events: { revision: number; actor: number; role: string; from: string | null; to: string; reason: string | null; createdAt: string }[];
};
export type ApprovalJob = {
    id: number; revisionNo: number; assetId: string; state: JobState; attempts: number; failureCode: string | null;
    leaseUntil: string | null; nextAttemptAt: string | null; lastAttemptAt: string | null;
    currentGrant: boolean; activePublicReference: boolean; requestedByCurrentAdmin: boolean;
    approval: { sakeNo: number; currentRevision: number } | null;
};
export type Duplicates = {
    version: number; currentRevision: number; limit: number; sourcesTruncated: boolean;
    submittedCapacityMl: number | null; submittedVariant: string | null; unavailableCatalogFields: string[];
    candidates: {
        catalog: Names & { no: number; kana: string | null; designation: string | null; brewery: Names; brand: Names };
        matchReasons: string[]; reviewDifferences: string[];
        sourceIdentifiers: { system: string; externalKey: string }[];
    }[];
};
export type ReviewFilter = { status: Status | ""; sort: "CREATED" | "UPDATED"; q: string; page: number };

const root = "/admin/sake-submissions";
const submission = (id: string) => root + "/" + encodeURIComponent(id);
export const adminPath = "/admin/submissions";

export const statusCode = (error: unknown) => axios.isAxiosError(error) ? error.response?.status : undefined;
export const accessDenied = (error: unknown) => [401, 403].includes(statusCode(error) ?? 0);
class UnsupportedPreviewFormat extends Error {}

export function reviewError(error: unknown) {
    if (error instanceof UnsupportedPreviewFormat) return "이미지 형식을 확인할 수 없습니다.";
    if (axios.isAxiosError(error) && typeof error.response?.data === "string") {
        if (error.response.data.startsWith("INFORMATION_LICENSE_REQUIRED:")) return "제보 정보의 유효한 이용허락이 필요합니다. 제보자에게 확인을 요청해 주세요.";
        if (error.response.data.startsWith("IMAGE_LICENSE_REQUIRED:")) return "원천 이미지의 유효한 이용허락이 필요합니다. 제보자에게 확인을 요청해 주세요.";
    }
    switch (statusCode(error)) {
        case 401: return "관리자 인증이 만료되었거나 계정을 이용할 수 없습니다.";
        case 403: return "현재 계정에 이 작업의 관리자 권한이 없습니다.";
        case 404: return "제보 또는 작업을 찾을 수 없습니다.";
        case 409: return "다른 검수로 상태가 바뀌었거나 요청이 충돌했습니다. 최신 리비전과 영수증을 확인해 주세요.";
        case 413: return "파일은 10MiB 이하로 올려 주세요.";
        case 415: return "JPEG 또는 PNG 이미지를 선택해 주세요.";
        case 422: return "편집 좌표, 이미지 형식 또는 입력한 값을 확인해 주세요.";
        case 429: return "편집 요청 한도에 도달했습니다. 잠시 기다리거나 기존 결과를 확인해 주세요.";
        case 503: return "승인 작업이 비활성화되었거나 서버가 잠시 요청을 처리할 수 없습니다. 현재 작업 상태를 확인해 주세요.";
        default: return errorMessage(error);
    }
}
export async function checkAdminAccess(signal: AbortSignal) {
    await api.get(root + "/access", { signal });
    return true;
}
export async function listReviews(filter: ReviewFilter, signal: AbortSignal) {
    return (await api.get<{ items: ReviewHead[]; page: number; hasMore: boolean }>(root, {
        params: { ...filter, status: filter.status || undefined }, signal,
    })).data;
}
export async function readReview(id: string, signal: AbortSignal) {
    return (await api.get<ReviewDetail>(submission(id), { signal })).data;
}
export async function readDuplicates(id: string, signal: AbortSignal) {
    return (await api.get<Duplicates>(submission(id) + "/duplicates", { signal })).data;
}
export async function readJob(id: string, job: number, signal: AbortSignal) {
    return (await api.get<ApprovalJob>(submission(id) + "/approval-job/" + job, { signal })).data;
}
export async function readAdminImage(id: string, attachment: string, signal: AbortSignal) {
    const { data } = await api.get<Blob>(submission(id) + "/attachments/" + encodeURIComponent(attachment), {
        signal, responseType: "blob",
    });
    if (data.type !== "image/jpeg" && data.type !== "image/png") throw new UnsupportedPreviewFormat();
    return data;
}

export type WritePath = "/revisions" | "/decisions" | "/approvals" | "/image-approvals" | `/approval-job/${number}/${"retry" | "cancel"}`;
export type ReviewWrite = { path: WritePath; body?: string; key?: string };
export async function writeReview(id: string, write: ReviewWrite, signal: AbortSignal) {
    const headers = write.body === undefined ? {} : {
        "Content-Type": "application/json",
        ...(write.key ? { "Idempotency-Key": write.key } : {}),
    };
    await api.post(submission(id) + write.path, write.body, { signal, headers });
}
