import api from "./axios";
import type { AccountClass, PairingDetail } from "./adminMembers";

export const recommendationRoot = "/admin/recommendations";
export const statuses = { RESERVED: "처리 중", COMPLETED: "완료", FAILED: "실패", TIMED_OUT: "시간 초과" } as const;
export const scopes = { GENERAL: "일반 회원", OPERATIONS: "운영 계정", TEST: "테스트 계정",
    UNCLASSIFIED: "미분류 계정", ALL: "전체 계정" } as const;
export const creditStates = { RESERVED: "예약", COMMITTED: "차감 확정", REFUNDED: "반환",
    NO_CHARGE: "차감 없음", UNRECORDED: "미기록" } as const;

type Status = keyof typeof statuses;
export type Scope = keyof typeof scopes;
export type Period = { from: string; through: string };
export type Cursor = { createdAt: number; id: string };
type Identity = { memberNo: number; displayName: string | null; accountClass: AccountClass; demo: boolean };
export type Row = Identity & { id: string; kind: "SAKE" | "FOOD"; input: string | null; createdAt: number;
    status: Status; resultCount: number | null; creditState: keyof typeof creditStates; charged: number | null };
export type ListFilter = Period & { scope: Scope; status: string; memberNo: string; food: string; requestId: string };
type Counts = { requested: number; completed: number; failed: number; timedOut: number; reserved: number };
export type Analytics = Period & { scope: Scope; totals: Counts & { members: number; spent: number };
    days: (Counts & { date: string })[]; foodRequests: number;
    foods: { label: string; requested: number; completed: number }[];
    sakes: { sakeNo: number; savedName: string | null; catalogExists: boolean; appearances: number;
        requests: number; firstPlace: number; averageRank: number }[];
    timing: { samples: number; averageSeconds: number | null; p50Seconds: number | null; p95Seconds: number | null };
    cache: { ready: number; pending: number; expired: number } };
export type RecommendationDetail = { member: Identity; pairing: PairingDetail; completedSeconds: number | null;
    events: { kind: "RESERVE" | "COMMIT" | "REFUND"; quantity: number; occurredAt: number }[] };

export async function searchRecommendations(filter: ListFilter, after: Cursor | null, signal: AbortSignal) {
    return (await api.post<{ items: Row[]; next: Cursor | null }>(recommendationRoot + "/search", {
        ...filter, status: filter.status || null, memberNo: filter.memberNo || null, requestId: filter.requestId || null, after,
    }, { signal })).data;
}

export async function getRecommendation(id: string, signal: AbortSignal) {
    return (await api.get<RecommendationDetail>(recommendationRoot + "/" + encodeURIComponent(id), { signal })).data;
}

export async function getRecommendationAnalytics(period: Period, scope: Scope, signal: AbortSignal) {
    return (await api.get<Analytics>(recommendationRoot + "/analytics", { params: { ...period, scope }, signal })).data;
}
