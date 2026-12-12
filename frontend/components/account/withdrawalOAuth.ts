import type { Withdrawal } from "@/app/api/accountSecurity";

const key = "sakezuki-withdrawal-oauth";
type Pending = Withdrawal & { memberNo: number };

export function saveWithdrawalOAuth(work: Withdrawal, memberNo: number) {
    sessionStorage.setItem(key, JSON.stringify({ id: work.id, receipt: work.receipt, expiresAt: work.expiresAt, memberNo }));
}

export function readWithdrawalOAuth(memberNo: number, consume = false): Pending | null {
    try {
        const raw = sessionStorage.getItem(key);
        if (consume) sessionStorage.removeItem(key);
        if (!raw) return null;
        const work = JSON.parse(raw) as Pending;
        if (work.memberNo === memberNo && Number.isFinite(work.expiresAt) && Date.now() < work.expiresAt * 1000
            && /^[0-9a-f-]{36}$/i.test(work.id) && /^[a-zA-Z0-9_-]{43}$/.test(work.receipt)) return work;
        sessionStorage.removeItem(key);
    } catch {
        try { sessionStorage.removeItem(key); } catch { /* 저장소를 쓸 수 없는 브라우저에서도 비밀번호 재인증은 가능하다. */ }
    }
    return null;
}
