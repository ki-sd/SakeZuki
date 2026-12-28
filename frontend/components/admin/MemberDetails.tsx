"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import {
    accountClasses, adminMemberError, changeAdminMember, memberActions, memberReasons, memberStatuses, readAdminMember,
    validMemberNumber, type AccountClass, type MemberAction, type MemberReason,
} from "@/app/api/adminMembers";
import { statusCode } from "@/app/api/admin-review";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import { useAdminDenied } from "./AdminBoundary";
import AdminPageHeading from "./AdminPageHeading";
import { MemberAudit, MemberCredits, MemberPairings, MemberPreferences, MemberProfile, MemberSubmissions } from "./MemberSections";
import { loginMethods, MemberStatusLabel } from "./MemberMetadata";

const consequences: Record<MemberAction, string> = {
    SUSPEND: "회원의 서비스 이용을 중단하고 모든 활성 로그인 세션을 종료합니다.",
    RESUME: "다시 로그인할 수 있게 합니다. 정지 전에 종료된 세션은 복구되지 않습니다.",
    CLASSIFY: "현재 분류를 기준으로 일반 서비스 통계가 다시 집계됩니다. 인증 권한과 크레딧 정책은 유지됩니다.",
    REVOKE_SESSIONS: "모든 기기의 로그인 세션을 종료합니다. 서비스 이용을 계속하려면 다시 로그인해야 합니다.",
};

const tabs = {
    profile: "기본 정보", preferences: "취향 및 온보딩", credits: "크레딧", pairings: "페어링 이용 내역",
    submissions: "사케 제보", audit: "관리 이력",
} as const;
type Tab = keyof typeof tabs;

export default function MemberDetails({ id, initialTab, classification }: { id: string; initialTab?: string; classification?: string }) {
    const [tab, setTab] = useState<Tab>(initialTab && Object.hasOwn(tabs, initialTab) ? initialTab as Tab : "profile");
    const [nextClass, setNextClass] = useState<AccountClass | "">("");
    const [expected, setExpected] = useState<number>();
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
        setAction(next); setReason(""); setNotice(""); setError(""); setNextClass("");
        setExpected(detail.data?.revision);
        dialog.current?.showModal();
        back.current?.focus();
    }

    async function apply() {
        if (!reason || pending.current || expected == null || (action === "CLASSIFY" && !nextClass)) return;
        pending.current = true; setBusy(true); setError("");
        const valid = guard();
        try {
            const result = await changeAdminMember(id, action, reason, expected, nextClass || undefined);
            if (!valid()) return;
            dialog.current?.close();
            setNotice(action === "CLASSIFY" ? "계정 분류를 저장했습니다." : action === "RESUME" ? "이용 정지를 해제했습니다." :
                action === "SUSPEND" ? `이용을 정지하고 세션 ${result.sessionsRevoked}개를 폐기했습니다.` :
                    `세션 ${result.sessionsRevoked}개를 폐기했습니다.`);
            void cache.invalidateQueries({ queryKey: ["admin-members"] });
            void cache.invalidateQueries({ queryKey: ["admin-member-data", id, "audit"] });
            void cache.invalidateQueries({ queryKey: ["admin-dashboard"] });
            await detail.refetch();
        } catch (failure) {
            if (!valid()) return;
            deny(failure);
            setError(adminMemberError(failure));
            if (statusCode(failure) === 409) {
                const latest = await detail.refetch();
                setExpected(latest.data?.revision);
                setReason("");
            }
        } finally { pending.current = false; if (valid()) setBusy(false); }
    }

    const target = detail.data;
    const self = member?.memberNo === target?.id;
    const canView = target?.status !== "WITHDRAWN";
    return <div className="space-y-4">
        <AdminPageHeading title={target?.name || (validId ? `회원 #${id}` : "회원 상세")}
            action={<Link href={`/admin/members${classification ? "?class=" + classification : ""}#member-${id}`}
                className="ui-button-secondary">회원 목록</Link>} />
        {!validId ? <p role="alert" className="ui-state">유효한 회원 번호가 아닙니다.</p> :
            detail.isPending ? <p role="status" className="ui-state">회원 정보를 불러오는 중…</p> :
            detail.isError ? <div className="ui-state" role="alert"><p>{adminMemberError(detail.error)}</p>
                <button className="ui-button-secondary mt-3" onClick={() => void detail.refetch()}>다시 불러오기</button></div> :
            target && <>
                <div className="ui-panel flex flex-wrap items-center gap-x-4 gap-y-2 p-4 text-sm">
                    <span className="font-medium">회원 #{id}</span>
                    <MemberStatusLabel status={target.status} />
                    <span>{accountClasses[target.accountClass]}{target.kind === "DEMO" && " · 체험"}</span>
                    <span>{target.joinedAt?.slice(0, 10) ?? "가입일 미기록"}</span>
                    <span>{loginMethods(target)}</span>{target.admin && <span>관리자</span>}
                </div>
                {target.status !== "WITHDRAWN" && <div className="space-y-3">
                    <h2 className="font-semibold">회원 조치</h2>
                    {self && <p className="text-sm text-stone-600">자기 계정에는 이용 정지 조치를 할 수 없습니다.</p>}
                    <div className="flex flex-wrap gap-2">
                        {target.status === "ACTIVE" && <button className="ui-button-secondary text-red-800" disabled={self || busy || detail.isFetching}
                            onClick={() => open("SUSPEND")}>이용 정지</button>}
                        {target.status === "SUSPENDED" && <button className="ui-button-secondary" disabled={busy || detail.isFetching}
                            onClick={() => open("RESUME")}>이용 정지 해제</button>}
                        <button className="ui-button-secondary" disabled={busy || detail.isFetching}
                            onClick={() => open("CLASSIFY")}>계정 분류 변경</button>
                        <button className="ui-button-secondary text-red-800" disabled={busy || detail.isFetching}
                            onClick={() => open("REVOKE_SESSIONS")}>전체 세션 강제 폐기</button>
                    </div>
                </div>}
                <div role="tablist" aria-label="회원 상세" className="flex flex-wrap gap-1 border-b border-stone-200"
                    onKeyDown={event => {
                        const keys = Object.keys(tabs) as Tab[];
                        const index = keys.indexOf(tab);
                        const next = event.key === "Home" ? keys[0] : event.key === "End" ? keys.at(-1)
                            : event.key === "ArrowRight" ? keys[(index + 1) % keys.length]
                            : event.key === "ArrowLeft" ? keys[(index + keys.length - 1) % keys.length] : undefined;
                        if (!next) return;
                        event.preventDefault();
                        setTab(next);
                        document.getElementById("member-tab-" + next)?.focus();
                    }}>
                    {(Object.keys(tabs) as Tab[]).map(key => <button key={key} role="tab" type="button"
                        id={"member-tab-" + key} aria-controls="member-tab-content" tabIndex={tab === key ? 0 : -1}
                        aria-selected={tab === key} onClick={() => setTab(key)}
                        className={"min-h-11 border-b-2 px-3 text-sm focus-visible:outline-2 focus-visible:outline-teal-700 " +
                            (tab === key ? "border-teal-700 font-semibold text-teal-800" : "border-transparent text-stone-600")}>{tabs[key]}</button>)}
                </div>
                <div id="member-tab-content" role="tabpanel" aria-labelledby={"member-tab-" + tab}>
                    {tab === "profile" ? <MemberProfile member={target} /> : tab === "audit" ? <MemberAudit id={id} />
                        : !canView ? <p className="ui-state">탈퇴 회원의 개인 서비스 기록을 열람할 수 없습니다.</p>
                            : tab === "preferences" ? <MemberPreferences id={id} required={target.onboardingRequired} />
                                : tab === "credits" ? <MemberCredits id={id} />
                                    : tab === "pairings" ? <MemberPairings id={id} />
                                        : <MemberSubmissions id={id} classification={classification} />}
                </div>
            </>}
        {notice && <p role="status" className="text-sm">{notice}</p>}
        <dialog ref={dialog} aria-labelledby="member-action-title" onCancel={event => { if (busy) event.preventDefault(); }}
            className="m-auto w-[calc(100%-2rem)] max-h-[85dvh] max-w-md space-y-4 overflow-y-auto rounded-xl bg-white p-5 text-stone-900 backdrop:bg-black/40">
            <h2 id="member-action-title" className="text-lg font-semibold">{memberActions[action]} 확인</h2>
            <p className="break-keep text-sm leading-6">{target?.name && target.name + " · "}회원 #{id}{target && " · " + memberStatuses[target.status]}. {consequences[action]}</p>
            {action === "CLASSIFY" && <label className="grid gap-1.5 text-sm font-medium">새 계정 분류
                <select className="ui-input w-full" value={nextClass} disabled={busy} onChange={event => setNextClass(event.target.value as AccountClass | "")}>
                    <option value="">분류를 선택해 주세요</option>
                    {Object.entries(accountClasses).filter(([key]) => key !== target?.accountClass)
                        .map(([key, title]) => <option key={key} value={key}>{title}</option>)}
                </select>
            </label>}
            <label className="grid gap-1.5 text-sm font-medium">조치 사유
                <select className="ui-input w-full" disabled={busy} value={reason} onChange={event => setReason(event.target.value as MemberReason | "")}>
                    <option value="">사유를 선택해 주세요</option>
                    {Object.entries(memberReasons).map(([value, title]) => <option key={value} value={value}>{title}</option>)}
                </select>
            </label>
            {error && <p role="alert" className="break-keep text-sm text-red-800">{error}</p>}
            <div className="flex flex-wrap gap-2">
                <button ref={back} type="button" className="ui-button-secondary" disabled={busy} onClick={() => dialog.current?.close()}>돌아가기</button>
                <button type="button" className={(action === "RESUME" || action === "CLASSIFY") ? "ui-button" : "ui-button bg-red-800 hover:bg-red-900"}
                    disabled={!reason || busy || detail.isFetching || (action === "CLASSIFY" && !nextClass)} onClick={() => void apply()}>{busy ? "처리 중…" : memberActions[action] + " 확정"}</button>
            </div>
        </dialog>
    </div>;
}
