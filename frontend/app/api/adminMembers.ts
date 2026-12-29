import api from "./axios";
import { errorMessage } from "./auth";
import { statusCode } from "./admin-review";

export const memberStatuses = { ACTIVE: "정상", SUSPENDED: "이용 정지", WITHDRAWN: "탈퇴" } as const;
export const memberKinds = { STANDARD: "일반 가입 유형", DEMO: "체험 회원" } as const;
export const memberActions = { SUSPEND: "이용 정지", RESUME: "이용 정지 해제", REVOKE_SESSIONS: "전체 세션 강제 폐기", CLASSIFY: "계정 분류 변경" } as const;
export const memberReasons = { SECURITY: "보안", ABUSE: "서비스 악용", SUPPORT: "회원 지원", POLICY: "운영 정책" } as const;
export const accountClasses = { GENERAL: "일반 회원", OPERATIONS: "운영 계정", TEST: "테스트 계정", UNCLASSIFIED: "미분류" } as const;
export type AccountClass = keyof typeof accountClasses;
export type MemberStatus = keyof typeof memberStatuses;
export type MemberKind = keyof typeof memberKinds;
export type MemberAction = keyof typeof memberActions;
export type MemberReason = keyof typeof memberReasons;
export type AdminMember = {
    id: number; status: MemberStatus; kind: MemberKind; sessions: number;
    password: boolean; google: boolean; naver: boolean;
    name: string | null; email: string | null; joinedAt: string | null; accountClass: AccountClass;
    revision: number; admin: boolean; onboarded: boolean; withdrawnAt: number | null; onboardingRequired: boolean;
};
export type MemberFilter = { q: string; status: string; kind: string; accountClass: string; method: string;
    onboarded: string; admin: string; from: string; through: string; sort: string };

const root = "/admin/members";
export const validMemberNumber = (value: string) => /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= BigInt("9223372036854775807");

export const listAdminMembers = async (filter: MemberFilter, after: number, signal: AbortSignal) => {
    const input = Object.fromEntries(Object.entries(filter).filter(([, value]) => value !== ""));
    return (await api.post<{ items: AdminMember[]; nextAfter: number | null }>(root + "/search", {
        ...input, after, onboarded: filter.onboarded ? filter.onboarded === "true" : undefined,
        admin: filter.admin ? filter.admin === "true" : undefined,
    }, { signal })).data;
};

export const readAdminMember = async (id: string, signal: AbortSignal) =>
    (await api.get<AdminMember>(root + "/" + encodeURIComponent(id), { signal })).data;

export const changeAdminMember = async (id: string, action: MemberAction, reason: MemberReason, revision: number, accountClass?: AccountClass) =>
    (await api.post<{ status: MemberStatus; sessionsRevoked: number }>(
        root + "/" + encodeURIComponent(id) + "/actions", { action, reason, revision, accountClass }, { _authRetried: true },
    )).data;

export function adminMemberError(error: unknown) {
    switch (statusCode(error)) {
        case 404: return "회원을 찾을 수 없습니다. 물리 삭제가 완료된 회원은 조회할 수 없습니다.";
        case 409: return "현재 상태에서는 조치할 수 없습니다. 마지막 활성 관리자, 자기 정지 또는 탈퇴 회원 여부를 확인해 주세요.";
        default: return errorMessage(error);
    }
}


type Page<T> = { items: T[]; next: number | null };
export type Profile = { roles: string[]; initialGranted: boolean; initialLimited: boolean; lastRetainedSessionAt: number | null };
export type Preferences = { stage: string; completedAt: number | null; taste: string | null; purpose: string | null; personalization: boolean };
export type Credits = {
    current: { balance: number; availableBalance: number; freeRemainingToday: number; freeDailyLimit: number;
        freeExpiresAtEpoch: number | null; initialBenefitLimited: boolean; accountPresent: boolean };
    operatorExempt: boolean;
    totals: { issued: number; spent: number; reserved: number; refunded: number; expired: number };
    ledger: Page<{ id: number; at: number; kind: string; delta: number; balanceAfter: number;
        reference: string; source: string | null; amount: number | null }>;
};
export type Pairing = { id: string; kind: string; status: string; input: string | null; createdAt: number;
    expiresAt: number | null; charged: number | null; reserved: number | null; refunded: boolean;
    resultCount: number | null; personalized: boolean | null; snapshotAvailable: boolean };
type PairingResult = { sakeNo: number | null; catalogExists: boolean; nameKo: string | null; nameJa: string | null;
    brewery: string | null; reason: string | null };
export type Pairings = { usage: { total: number; completed: number; failed: number; reserved: number; spent: number;
    lastAt: number | null }; requests: Page<Pairing> };
export type PairingDetail = { request: Pairing; results: PairingResult[]; selectedSake: PairingResult | null };
export type Submissions = { totals: { total: number; pending: number; revision: number; approved: number; rejected: number; cancelled: number };
    requests: Page<{ id: string; status: string; nameKo: string | null; nameJa: string | null; brewery: string | null;
        attachment: string | null; createdAt: string; updatedAt: string; reviewedAt: string | null;
        reviewer: number | null; reason: string | null; sakeNo: number | null }> };
export type Audit = Page<{ id: number; actor: number | null; at: number; operation: MemberAction; reason: MemberReason;
    beforeStatus: MemberStatus; afterStatus: MemberStatus; beforeClass: AccountClass | null; afterClass: AccountClass | null; revokedCount: number }>;

export async function readMemberSection<T>(id: string, section: string, signal: AbortSignal,
        params?: Record<string, string | number | undefined>) {
    return (await api.get<T>(root + "/" + encodeURIComponent(id) + "/" + section, { signal, params })).data;
}
