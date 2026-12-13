import { parseSubmissionDate } from "../../commons/submission-date";
import type { ReviewWrite, WritePath } from "../../app/api/admin-review";
import type { Range, Status } from "../../app/api/submissions";

export type JobState = "PENDING" | "PROCESSING" | "RETRYABLE_FAILURE" | "REQUIRES_REVIEW" | "CANCELLED" | "COMPLETED";

export const reviewLabels: Record<Status, string> = {
    PENDING: "검수 대기", NEEDS_REVISION: "보완 요청", CANCELLED: "제보 취소", REJECTED: "반려", APPROVED: "승인 완료",
};
export const jobLabels: Record<JobState, string> = {
    PENDING: "작업 대기", PROCESSING: "이미지 승격 중", RETRYABLE_FAILURE: "재시도 가능",
    REQUIRES_REVIEW: "재검수 필요", CANCELLED: "작업 중단", COMPLETED: "작업 완료",
};
export const activeJob = (state: JobState) => ["PENDING", "PROCESSING", "RETRYABLE_FAILURE"].includes(state);
export function jobInterval(state: JobState | undefined, errors: number) {
    if (!state || !activeJob(state)) return false;
    return Math.min(5000 * 2 ** Math.min(errors, 3), 40000);
}
export function reviewActions(status: Status, active: boolean, state?: JobState, own = false) {
    return {
        edit: status === "PENDING" && !active,
        retry: status === "PENDING" && state === "RETRYABLE_FAILURE" && own,
        cancel: status === "PENDING" && !!state && activeJob(state),
    };
}
export function rightsUtc(input: string): string | null {
    if (!/^\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d)?$/.test(input) || input.slice(0, 4) < "1000") return null;
    const parsed = parseSubmissionDate(input);
    return parsed === null ? null : new Date(parsed).toISOString();
}

export function displayValue(value: string | number | boolean | Range | null | undefined): string {
    if (value == null) return "미입력";
    if (value === "") return "빈 문자열";
    if (typeof value === "object") return value.max == null ? String(value.min) : `${value.min} ~ ${value.max}`;
    if (typeof value === "boolean") return value ? "예" : "아니요";
    return String(value);
}

export const failureLabels: Record<string, string> = {
    INFORMATION_LICENSE_REQUIRED: "제보 정보의 유효한 이용허락을 다시 확인해 주세요.",
    IMAGE_LICENSE_REQUIRED: "원천 이미지의 유효한 이용허락을 다시 확인해 주세요.",
    DELIVERY_PUT_IO: "승격 이미지 저장 중 통신에 실패했습니다.",
    DELIVERY_GET_IO: "승격 이미지 확인 중 통신에 실패했습니다.",
    STAGING_IO: "비공개 첨부 읽기 중 통신에 실패했습니다.",
    STORAGE_UNCONFIGURED: "이미지 저장소가 구성되지 않았습니다.",
    RIGHTS_CHANGED: "이미지 권리 상태가 변경되어 작업을 다시 검토해야 합니다.",
    DB_LOCK_CONTENTION: "다른 작업의 DB 잠금으로 처리가 지연됐습니다.",
    STORAGE_IO: "저장소와 통신하는 중 문제가 발생했습니다.",
    ADMIN_ACCESS_CHANGED: "승인 요청 관리자의 권한 또는 계정 상태가 변경되었습니다.",
    CATALOG_OR_SUBMISSION_CONFLICT: "상품 또는 제보의 상태가 변경되어 다시 검수해야 합니다.",
    CANCELLED_BY_ADMIN: "관리자가 승격 작업을 중단했습니다.",
    VERIFICATION_FAILED: "저장 객체의 검증에 실패했습니다.",
};

export function keyedWrite(path: WritePath, body: object): ReviewWrite {
    return { path, body: JSON.stringify(body), key: crypto.randomUUID() };
}

export function sameReview(expected: { version: number; jobId?: number }, version: number, jobId?: number) {
    return expected.version === version && expected.jobId === jobId;
}

export function hasChanged(before: unknown, after: unknown) {
    return JSON.stringify(before ?? null) !== JSON.stringify(after ?? null);
}
