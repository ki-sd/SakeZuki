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
export const cacheResults = { UNOBSERVED: "미관측", NOT_APPLICABLE: "공용 캐시 대상 아님",
    HIT: "즉시 재사용", MISS: "미적중", RECHECK_HIT: "재확인 후 재사용", ERROR: "캐시 오류" } as const;
export const failureReasons: Record<string, string> = { NO_CANDIDATES: "후보 부족", INPUT: "입력 검증",
    PROVIDER_TIMEOUT: "공급자 시간 초과", PROVIDER_LIMIT: "공급자 요청 제한", PROVIDER_ERROR: "공급자 오류",
    RESPONSE_FORMAT: "응답 형식 오류", CACHE_ERROR: "캐시 처리 오류", GENERATION_BUSY: "생성 잠금 또는 한도",
    INTERNAL: "내부 처리 오류", UNCLASSIFIED: "미분류", UNOBSERVED: "관측 기록 없음" };
type Tokens = { input: number | null; output: number | null; total: number | null;
    cached: number | null; thoughts: number | null };
export type Observation = { cache: keyof typeof cacheResults; legacyReuse: boolean; transportComplete: boolean;
    totalMillis: number; stageMillis: Partial<Record<"CANDIDATES" | "CACHE" | "MODEL" | "VALIDATION_RANK", number>>;
    failure: string | null; attempts: { model: string | null; httpStatus: number | null; millis: number;
        retry: boolean; timeout: boolean; tokens: Tokens | null }[] };
type ProviderUsage = { model: string | null; attempts: number; succeeded: number; failed: number;
    retries: number; timeouts: number; limited: number; missingUsage: number; inputTokens: number | null;
    outputTokens: number | null; totalTokens: number | null; cachedTokens: number | null; thoughtTokens: number | null };
export type ObservationAnalytics = {
    coverage: { observed: number; completeTransport: number; completeAttempts: number; cacheEligible: number; hit: number; miss: number;
        recheckHit: number; cacheError: number; notApplicable: number; cacheUnobserved: number;
        withoutCalls: number; reusedWithoutCalls: number; legacyWithoutCalls: number; timedOutRequests: number };
    usage: ProviderUsage; models: ProviderUsage[];
    days: { date: string; observed: number; attempts: number }[];
    latency: { metric: string; samples: number; averageMillis: number; p50Millis: number; p95Millis: number }[];
    failures: { type: string; requests: number }[];
};
export type Analytics = Period & { scope: Scope; totals: Counts & { members: number; spent: number };
    days: (Counts & { date: string })[]; foodRequests: number;
    foods: { label: string; requested: number; completed: number }[];
    sakes: { sakeNo: number; savedName: string | null; catalogExists: boolean; appearances: number;
        requests: number; firstPlace: number; averageRank: number }[];
    timing: { samples: number; averageSeconds: number | null; p50Seconds: number | null; p95Seconds: number | null };
    cache: { ready: number; pending: number; expired: number }; observation?: ObservationAnalytics };
export type RecommendationDetail = { observation?: Observation | null; member: Identity; pairing: PairingDetail; completedSeconds: number | null;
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
