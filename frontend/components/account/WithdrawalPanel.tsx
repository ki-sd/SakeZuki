"use client";

import { useQuery } from "@tanstack/react-query";
import { isAxiosError } from "axios";
import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import {
    prepareSocial, provePassword, readAccountSecurity, readWithdrawal, startWithdrawal, stopAccountIntent,
    type Withdrawal, type WithdrawalStage,
} from "@/app/api/accountSecurity";
import { captureSession, checkWithdrawalReceipt, errorMessage, submitWithdrawal } from "@/app/api/auth";
import { getMemberFeatures, memberFeaturesKey } from "@/app/api/memberFeatures";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import { readWithdrawalOAuth, saveWithdrawalOAuth } from "./withdrawalOAuth";

type Work = Withdrawal & { session: ReturnType<typeof captureSession> };
type Outcome = "accepted" | "unconfirmed" | null;

export default function WithdrawalPanel() {
    const { member, status } = useAuth();
    const guard = useSessionGuard();
    const dialog = useRef<HTMLDialogElement>(null);
    const back = useRef<HTMLButtonElement>(null);
    const form = useRef<HTMLFormElement>(null);
    const pending = useRef(false);
    const [work, setWork] = useState<Work | null>(null);
    const [stage, setStage] = useState<WithdrawalStage>("REAUTH_REQUIRED");
    const [outcome, setOutcome] = useState<Outcome>(null);
    const [consent, setConsent] = useState(false);
    const [expired, setExpired] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const heading = useRef<HTMLHeadingElement>(null);
    const feature = useQuery({ queryKey: memberFeaturesKey, queryFn: getMemberFeatures, enabled: !!member, retry: false });
    const security = useQuery({ queryKey: ["withdrawal-methods", member?.memberNo], queryFn: readAccountSecurity,
        enabled: !!member && feature.data?.withdrawal === true, retry: false });

    useEffect(() => {
        if (!member || !feature.data?.withdrawal) return;
        const saved = readWithdrawalOAuth(member.memberNo);
        if (!saved) return;
        const session = captureSession();
        let live = true;
        readWithdrawal(saved.id).then(result => {
            if (!live) return;
            readWithdrawalOAuth(member.memberNo, true);
            setStage(result.stage);
            if (result.stage === "EXPIRED" || result.stage === "CANCELLED") setExpired(true);
            else setWork({ ...saved, session });
            if (new URLSearchParams(window.location.search).has("reauth-error")) {
                setError("Google 재인증을 완료하지 못했습니다. 다시 시도하거나 취소해 주세요.");
            }
        }).catch(() => {
            if (!live) return;
            readWithdrawalOAuth(member.memberNo, true);
            setError("저장된 재인증 상태를 확인할 수 없습니다. 탈퇴를 다시 시작해 주세요.");
        });
        return () => { live = false; };
    }, [member, feature.data?.withdrawal]);

    useEffect(() => {
        if (!work) return;
        const timer = window.setTimeout(() => {
            setWork(null);
            setExpired(true);
            dialog.current?.close();
        }, Math.max(0, work.expiresAt * 1000 - Date.now()));
        return () => window.clearTimeout(timer);
    }, [work]);

    useEffect(() => { if (outcome) heading.current?.focus(); }, [outcome]);
    useEffect(() => {
        if (stage === "PROVED") return;
        if (stage === "REAUTH_REQUIRED") form.current?.querySelector("input")?.focus();
    }, [stage, work]);

    async function run(action: (valid: () => boolean) => Promise<void>, keepResult = false) {
        if (pending.current) return;
        pending.current = true; setBusy(true); setError(""); setNotice("");
        const valid = guard();
        try { await action(valid); }
        catch (failure) {
            if (valid() || keepResult) {
                const code = isAxiosError(failure) ? failure.response?.status : undefined;
                if (code === 409 && work) {
                    const latest = await readWithdrawal(work.id).catch(() => null);
                    if (valid() && latest?.stage === "EXPIRED") { setWork(null); setExpired(true); }
                }
                setError(code === 429 ? "요청이 많습니다. 잠시 뒤 다시 시도해 주세요." : errorMessage(failure));
            }
        } finally { pending.current = false; setBusy(false); }
    }

    function finish(accepted: boolean) {
        setOutcome(accepted ? "accepted" : "unconfirmed");
        if (accepted) setWork(null);
    }

    if (outcome) return <section className="ui-panel mx-auto max-w-2xl space-y-4 p-5 sm:p-8">
        <h1 ref={heading} tabIndex={-1} className="text-2xl font-semibold">{outcome === "accepted" ? "회원 탈퇴를 접수했습니다" : "탈퇴 접수 여부를 확인할 수 없습니다"}</h1>
        {outcome === "accepted" ? <>
            <p className="break-keep leading-7">계정 접근과 로그인 세션이 종료되었습니다. 개인정보 정리는 접수 이후 진행됩니다.</p>
            <Link href="/" className="ui-button">홈으로</Link>
        </> : <>
            <p role="status" className="break-keep leading-7">{expired ? "접수 확인 기간이 만료되었습니다." : "서버에서 접수 여부를 확인하지 못했습니다."}</p>
            {work && <button type="button" className="ui-button" disabled={busy} onClick={() => void run(async () => {
                finish(await checkWithdrawalReceipt(work, work.session));
            }, true)}>{busy ? "접수 확인 중…" : "접수 여부 다시 확인"}</button>}
            <Link href="/" className="ui-button-secondary">홈으로</Link>
        </>}
    </section>;

    if (status === "loading" || member && feature.isPending) return <p role="status" className="ui-state">탈퇴 기능을 확인하고 있습니다…</p>;
    if (!member) return <div className="ui-state"><p>회원 탈퇴는 로그인이 필요합니다.</p>
        <Link href="/login?returnTo=%2Faccount%2Fwithdrawal" className="ui-button mt-4">로그인</Link></div>;
    if (feature.isError) return <div className="ui-state" role="alert"><p>탈퇴 기능을 확인하지 못했습니다.</p>
        <button className="ui-button-secondary mt-4" onClick={() => void feature.refetch()}>다시 확인</button></div>;
    if (!feature.data?.withdrawal) return <div className="ui-state"><p>현재 회원 탈퇴 기능을 이용할 수 없습니다.</p>
        <Link className="ui-button-secondary mt-4" href="/account">마이페이지</Link></div>;

    const password = security.data?.password === true;
    const google = security.data?.googleReauthentication === true &&
        security.data.methods.some(method => method.provider === "GOOGLE" && method.connected > 0);
    const current = work?.session.memberNo === member.memberNo && work?.session.generation === captureSession().generation ? work : null;
    const blocked = busy || security.isPending || security.isError;

    return <section className="ui-panel mx-auto max-w-2xl space-y-5 p-5 sm:p-8">
        <Link href="/account" className="inline-block text-sm underline underline-offset-4">마이페이지</Link>
        <h1 className="text-2xl font-semibold">회원 탈퇴</h1>
        <ul className="list-disc space-y-2 pl-5 text-sm leading-6 text-stone-700">
            <li>탈퇴한 계정은 복구할 수 없으며 모든 기기의 로그인 세션이 종료됩니다.</li>
            <li>회원 정보와 개인 추천 기록이 삭제되며 남은 무료 크레딧은 소멸합니다.</li>
            <li>재가입 시 최초 무료 혜택이 제한될 수 있습니다.</li>
            <li>적법한 이용 권리가 확보된 승인 제보와 공개 카탈로그 자료는 유지될 수 있습니다.</li>
        </ul>
        <div className="space-y-4 border-t border-stone-200 pt-5">
            {security.isPending && <p role="status">재인증 수단을 확인하고 있습니다…</p>}
            {security.isError && <button className="ui-button-secondary" onClick={() => void security.refetch()}>재인증 수단 다시 확인</button>}
            {!blocked && !password && !google && <p className="break-keep text-sm">이 계정에서 지원하는 탈퇴 재인증 수단이 없습니다. 네이버 로그인만 연결한 계정은 현재 재인증할 수 없습니다.</p>}
            {!current && (password || google) && <button className="ui-button-secondary" disabled={blocked} onClick={() => void run(async valid => {
                const session = captureSession();
                const next = await startWithdrawal();
                if (valid()) { setExpired(false); setWork({ ...next, session }); setStage("REAUTH_REQUIRED"); }
            })}>{expired ? "탈퇴 다시 시작" : "탈퇴 재인증 시작"}</button>}
            {current && <><h2 className="font-semibold">{stage === "PROVED" ? "재인증 완료" : "본인 재인증"}</h2>
                {stage !== "PROVED" && <div className="space-y-3">
                    {(stage === "REAUTH_OAUTH" || stage === "REAUTH_RUNNING") && <p role="status" className="text-sm">Google 재인증 결과를 기다리고 있습니다.</p>}
                    {password && stage === "REAUTH_REQUIRED" && <form ref={form} className="space-y-2" onSubmit={event => {
                        event.preventDefault();
                        const element = event.currentTarget;
                        const value = String(new FormData(element).get("password") ?? "");
                        element.reset();
                        if (value) void run(async valid => {
                            const next = await provePassword(current.id, value);
                            if (valid() && next.stage === "PROVED") setStage("PROVED");
                        });
                    }}>
                        <label className="block text-sm font-medium" htmlFor="withdrawal-password">현재 비밀번호</label>
                        <input className="ui-input w-full" id="withdrawal-password" name="password" type="password" autoComplete="current-password" required />
                        <button className="ui-button" disabled={blocked}>비밀번호로 재인증</button>
                    </form>}
                    {google && stage === "REAUTH_REQUIRED" && <button className="ui-button-secondary" disabled={blocked} onClick={() => void run(async valid => {
                        saveWithdrawalOAuth(current, member.memberNo);
                        try {
                            const { path } = await prepareSocial(current.id, true, "GOOGLE");
                            if (!valid() || path !== "/api/auth/account-security/oauth/start/" + current.id) throw new Error("재인증 경로를 확인할 수 없습니다.");
                            window.location.assign(path);
                        } catch (failure) {
                            readWithdrawalOAuth(member.memberNo, true);
                            throw failure;
                        }
                    })}>Google로 재인증</button>}
                </div>}
                <div className="flex flex-wrap gap-2">
                    <button className="ui-button-secondary" disabled={busy} onClick={() => void run(async valid => {
                        await stopAccountIntent(current.id);
                        if (valid()) { setWork(null); setNotice("회원 탈퇴를 취소했습니다."); }
                    })}>탈퇴 취소</button>
                    {stage === "PROVED" && <button type="button" disabled={busy} className="ui-button bg-red-800 hover:bg-red-900"
                        onClick={() => { setConsent(false); dialog.current?.showModal(); back.current?.focus(); }}>탈퇴 최종 확인</button>}
                </div>
            </>}
            {expired && <p role="status" className="text-sm">재인증 유효기간이 지났거나 작업이 종료되었습니다. 다시 시작해 주세요.</p>}
            {notice && <p role="status" className="text-sm">{notice}</p>}
            {error && <p role="alert" className="break-keep text-sm text-red-800">{error}</p>}
            <dialog ref={dialog} aria-labelledby="withdrawal-confirm-title" onCancel={event => { if (busy) event.preventDefault(); }}
                className="m-auto w-[calc(100%-2rem)] max-w-md space-y-4 rounded-xl bg-white p-5 text-stone-900 backdrop:bg-black/40">
                <h2 id="withdrawal-confirm-title" className="text-lg font-semibold">회원 탈퇴를 확정할까요?</h2>
                <label className="flex items-start gap-3 text-sm leading-6">
                    <input type="checkbox" className="mt-1 size-4 shrink-0" checked={consent} disabled={busy} onChange={event => setConsent(event.target.checked)} />
                    <span>안내를 확인했으며 복구할 수 없는 회원 탈퇴에 동의합니다.</span>
                </label>
                {error && <p role="alert" className="break-keep text-sm text-red-800">{error}</p>}
                <div className="flex flex-wrap gap-2">
                    <button ref={back} type="button" className="ui-button-secondary" disabled={busy} onClick={() => { dialog.current?.close(); setError(""); }}>돌아가기</button>
                    <button type="button" className="ui-button bg-red-800 hover:bg-red-900" disabled={!consent || busy || !current}
                        onClick={() => current && void run(async () => {
                            const accepted = await submitWithdrawal(current.id, current, current.session);
                            dialog.current?.close();
                            finish(accepted);
                        }, true)}>{busy ? "탈퇴 접수 확인 중…" : "회원 탈퇴 확정"}</button>
                </div>
            </dialog>
        </div>
    </section>;
}
