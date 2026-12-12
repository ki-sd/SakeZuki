import api from "./axios";
import { errorMessage } from "./auth";
import { statusCode } from "./admin-review";

export const memberStatuses = { ACTIVE: "정상", SUSPENDED: "이용 정지", WITHDRAWN: "탈퇴" } as const;
export const memberKinds = { STANDARD: "일반 회원", DEMO: "체험 회원" } as const;
export const memberActions = { SUSPEND: "이용 정지", RESUME: "이용 정지 해제", REVOKE_SESSIONS: "전체 세션 강제 폐기" } as const;
export const memberReasons = { SECURITY: "보안", ABUSE: "서비스 악용", SUPPORT: "회원 지원", POLICY: "운영 정책" } as const;
export type MemberStatus = keyof typeof memberStatuses;
export type MemberKind = keyof typeof memberKinds;
export type MemberAction = keyof typeof memberActions;
export type MemberReason = keyof typeof memberReasons;
export type AdminMember = {
    id: number; status: MemberStatus; kind: MemberKind; sessions: number;
    password: boolean; google: boolean; naver: boolean;
};
export type MemberFilter = { id: string; status: MemberStatus | ""; kind: MemberKind | "" };

const root = "/admin/members";
export const validMemberNumber = (value: string) => /^[1-9][0-9]{0,18}$/.test(value) && BigInt(value) <= BigInt("9223372036854775807");

export const listAdminMembers = async (filter: MemberFilter, after: number, signal: AbortSignal) =>
    (await api.get<{items: AdminMember[]; nextAfter: number | null}>(root, {
        signal, params: { after, id: filter.id || undefined, kind: filter.kind || undefined, status: filter.status || undefined },
    })).data;

export const readAdminMember = async (id: string, signal: AbortSignal) =>
    (await api.get<AdminMember>(root + "/" + encodeURIComponent(id), { signal })).data;

export const changeAdminMember = async (id: string, action: MemberAction, reason: MemberReason) =>
    (await api.post<{ status: MemberStatus; sessionsRevoked: number }>(
        root + "/" + encodeURIComponent(id) + "/actions", { action, reason }, { _authRetried: true },
    )).data;

export function adminMemberError(error: unknown) {
    switch (statusCode(error)) {
        case 404: return "회원을 찾을 수 없습니다. 물리 삭제가 완료된 회원은 조회할 수 없습니다.";
        case 409: return "현재 상태에서는 조치할 수 없습니다. 마지막 활성 관리자, 자기 정지 또는 탈퇴 회원 여부를 확인해 주세요.";
        default: return errorMessage(error);
    }
}
