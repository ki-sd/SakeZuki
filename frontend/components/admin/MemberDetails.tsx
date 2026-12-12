"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import {
    adminMemberError, changeAdminMember, memberActions, memberKinds, memberReasons, readAdminMember,
    validMemberNumber, type MemberAction, type MemberReason,
} from "@/app/api/adminMembers";
import { statusCode } from "@/app/api/admin-review";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import { useAdminDenied } from "./AdminBoundary";
import { loginMethods, MemberStatusLabel } from "./MemberMetadata";

const consequences: Record<MemberAction, string> = {
    SUSPEND: "회원의 서비스 이용을 중단하고 모든 활성 로그인 세션을 종료합니다.",
    RESUME: "다시 로그인할 수 있게 합니다. 정지 전에 종료된 세션은 복구되지 않습니다.",
    REVOKE_SESSIONS: "모든 기기의 로그인 세션을 종료합니다. 서비스 이용을 계속하려면 다시 로그인해야 합니다.",
};

export default function MemberDetails({ id }: { id: string }) {
    const cache = useQueryClient();
    const guard = useSessionGuard();
    const deny = useAdminDenied();
    const { member } = useAuth();
    const dialog = useRef<HTMLDialogElement>(null);
    const back = useRef<HTMLButtonElement>(null);
    const pending = useRef(false);
    const [action, setAction] = useState<MemberAction>("SUSPEND");
    const [reason, setReason] = useState<MemberReason | "">("");
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const validId = validMemberNumber(id);
    const detail = useQuery({ queryKey: ["admin-member", id], queryFn: ({ signal }) => readAdminMember(id, signal), enabled: validId });
    useEffect(() => { if (detail.error) deny(detail.error); }, [deny, detail.error]);

    function open(next: MemberAction) {
        setAction(next); setReason(""); setNotice(""); setError("");
        dialog.current?.showModal();
        back.current?.focus();
    }

    async function apply() {
        if (!reason || pending.current) return;
        pending.current = true; setBusy(true); setError("");
        const valid = guard();
        try {
            const result = await changeAdminMember(id, action, reason);
            if (!valid()) return;
            dialog.current?.close();
            setNotice(action === "RESUME" ? "이용 정지를 해제했습니다." :
                action === "SUSPEND" ? `이용을 정지하고 세션 ${result.sessionsRevoked}개를 폐기했습니다.` :
                    `세션 ${result.sessionsRevoked}개를 폐기했습니다.`);
            void cache.invalidateQueries({ queryKey: ["admin-members"] });
            await detail.refetch();
        } catch (failure) {
            if (!valid()) return;
            deny(failure);
            setError(adminMemberError(failure));
            if (statusCode(failure) === 409) {
                await detail.refetch();
                setReason("");
            }
        } finally { pending.current = false; if (valid()) setBusy(false); }
    }

    const target = detail.data;
    const self = member?.memberNo === target?.id;
    return <section className="ui-panel mx-auto max-w-3xl space-y-5 p-5 sm:p-8">
        <Link href="/admin/members" className="inline-block text-sm underline underline-offset-4">회원 목록</Link>
        <h1 className="text-2xl font-semibold">{validId ? `회원 #${id}` : "회원 상세"}</h1>
        {!validId ? <p role="alert" className="ui-state">유효한 회원 번호가 아닙니다.</p> :
            detail.isPending ? <p role="status" className="ui-state">회원 정보를 불러오는 중…</p> :
            detail.isError ? <div className="ui-state" role="alert"><p>{adminMemberError(detail.error)}</p>
                <button className="ui-button-secondary mt-3" onClick={() => void detail.refetch()}>다시 불러오기</button></div> :
            target && <>
                <dl className="grid grid-cols-[auto_minmax(0,1fr)] items-center gap-x-6 gap-y-4 border-y border-stone-200 py-5 text-sm">
                    <dt>회원 상태</dt><dd><MemberStatusLabel status={target.status} /></dd>
                    <dt>회원 종류</dt><dd>{memberKinds[target.kind]}</dd>
                    <dt>로그인 수단</dt><dd className="break-keep">{loginMethods(target)}</dd>
                    <dt>활성 세션</dt><dd className="tabular-nums">{target.sessions}개</dd>
                </dl>
                {target.status !== "WITHDRAWN" && <div className="space-y-3">
                    <h2 className="font-semibold">회원 조치</h2>
                    {self && <p className="text-sm text-stone-600">자기 계정에는 이용 정지 조치를 할 수 없습니다.</p>}
                    <div className="flex flex-wrap gap-2">
                        {target.status === "ACTIVE" && <button className="ui-button-secondary text-red-800" disabled={self || busy || detail.isFetching}
                            onClick={() => open("SUSPEND")}>이용 정지</button>}
                        {target.status === "SUSPENDED" && <button className="ui-button-secondary" disabled={busy || detail.isFetching}
                            onClick={() => open("RESUME")}>이용 정지 해제</button>}
                        <button className="ui-button-secondary text-red-800" disabled={busy || detail.isFetching}
                            onClick={() => open("REVOKE_SESSIONS")}>전체 세션 강제 폐기</button>
                    </div>
                </div>}
            </>}
        {notice && <p role="status" className="text-sm">{notice}</p>}
        <dialog ref={dialog} aria-labelledby="member-action-title" onCancel={event => { if (busy) event.preventDefault(); }}
            className="m-auto w-[calc(100%-2rem)] max-w-md space-y-4 rounded-xl bg-white p-5 text-stone-900 backdrop:bg-black/40">
            <h2 id="member-action-title" className="text-lg font-semibold">{memberActions[action]} 확인</h2>
            <p className="break-keep text-sm leading-6">회원 #{id}에게 이 조치를 적용합니다. {consequences[action]}</p>
            <label className="grid gap-1.5 text-sm font-medium">조치 사유
                <select className="ui-input w-full" disabled={busy} value={reason} onChange={event => setReason(event.target.value as MemberReason | "")}>
                    <option value="">사유를 선택해 주세요</option>
                    {Object.entries(memberReasons).map(([value, title]) => <option key={value} value={value}>{title}</option>)}
                </select>
            </label>
            {error && <p role="alert" className="break-keep text-sm text-red-800">{error}</p>}
            <div className="flex flex-wrap gap-2">
                <button ref={back} type="button" className="ui-button-secondary" disabled={busy} onClick={() => dialog.current?.close()}>돌아가기</button>
                <button type="button" className={action === "RESUME" ? "ui-button" : "ui-button bg-red-800 hover:bg-red-900"}
                    disabled={!reason || busy || detail.isFetching} onClick={() => void apply()}>{busy ? "처리 중…" : memberActions[action] + " 확정"}</button>
            </div>
        </dialog>
    </section>;
}
