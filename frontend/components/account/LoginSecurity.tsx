"use client";

import { useQuery } from "@tanstack/react-query";
import { isAxiosError } from "axios";
import { useEffect, useRef, useState } from "react";
import {
    confirmAccountIntent, confirmUnlink, createAccountIntent, prepareSocial, provePassword, readAccountSecurity, stopAccountIntent,
    type Intent, type Provider,
} from "@/app/api/accountSecurity";
import { errorMessage } from "@/app/api/auth";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import LoginSessions from "@/components/account/LoginSessions";

const names: Record<Provider, string> = { GOOGLE: "Google", NAVER: "네이버" };
const terminal = new Set(["DONE", "CANCELLED", "EXPIRED"]);

export default function LoginSecurity({ memberNo }: { memberNo: number }) {
    const guard = useSessionGuard();
    const panel = useRef<HTMLDetailsElement>(null);
    const dialog = useRef<HTMLDialogElement>(null);
    const inFlight = useRef(false);
    const [open, setOpen] = useState(false);
    const [chosen, setChosen] = useState("");
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const [retryUntil, setRetryUntil] = useState(0);
    const query = useQuery({
        queryKey: ["login-security", memberNo], queryFn: readAccountSecurity, enabled: open, retry: false,
        refetchOnWindowFocus: false,
    });

    useEffect(() => {
        if (window.location.hash === "#login-security" && panel.current) {
            panel.current.open = true;
            panel.current.scrollIntoView();
            if (new URLSearchParams(window.location.search).get("security") === "oauth-error") {
                const timer = window.setTimeout(() => setError("제공자 인증을 완료하지 못했습니다. 저장된 작업을 확인해 주세요."), 0);
                return () => window.clearTimeout(timer);
            }
        }
    }, []);

    useEffect(() => {
        if (!retryUntil) return;
        const timer = window.setTimeout(() => setRetryUntil(0), retryUntil);
        return () => window.clearTimeout(timer);
    }, [retryUntil]);

    const data = query.data;
    const active = data?.intents.filter(intent => !terminal.has(intent.stage)) ?? [];
    const current = active.find(intent => intent.id === chosen) ?? active[0];
    const expired = !current && data?.intents.some(intent => intent.stage === "EXPIRED");
    const disabled = busy || retryUntil !== 0;
    const label = (intent: Intent) => names[intent.provider] + (intent.operation === "LINK" ? " 연결" : " 해제");

    async function run(operation: (valid: () => boolean) => Promise<void>, recoverId?: string) {
        if (inFlight.current || retryUntil) return;
        inFlight.current = true;
        setBusy(true);
        setError("");
        setNotice("");
        const valid = guard();
        try {
            await operation(valid);
        } catch (failure) {
            if (!valid()) return;
            const status = isAxiosError(failure) ? failure.response?.status : undefined;
            if (status === 429) {
                const seconds = Number(isAxiosError(failure) ? failure.response?.headers["retry-after"] : 10);
                setRetryUntil((Number.isFinite(seconds) && seconds > 0 ? seconds : 10) * 1000);
            }
            if (recoverId && (!status || status === 401)) {
                const latest = await query.refetch();
                if (!valid()) return;
                if (latest.data?.intents.some(intent => intent.id === recoverId && intent.stage === "DONE")) {
                    setNotice("저장된 변경을 확인했습니다.");
                    return;
                }
            }
            setError(status === 429 ? "요청이 많습니다. 잠시 후 다시 시도해 주세요." : errorMessage(failure));
        } finally {
            inFlight.current = false;
            if (valid()) setBusy(false);
        }
    }

    function startSocial(reAuth: boolean, provider: Provider) {
        if (!current) return;
        void run(async valid => {
            const { path } = await prepareSocial(current.id, reAuth, provider);
            if (!valid()) return;
            if (!/^\/api\/auth\/account-security\/oauth\/start\/[0-9a-f-]{36}$/.test(path))
                throw new Error("잘못된 인증 주소");
            window.location.assign(path);
        });
    }

    const googleProof = data?.googleReauthentication && data.methods.some(method => method.provider === "GOOGLE" && method.connected)
        && !(current?.operation === "UNLINK" && current.provider === "GOOGLE");
    const awaitingConfirmation = current?.stage === "CONFIRM"
        || current?.stage === "PROVED" && current.operation === "UNLINK";

    return <details id="login-security" ref={panel} className="ui-panel p-4 sm:p-8"
        onToggle={event => setOpen(event.currentTarget.open)}>
        <summary className="min-h-11 cursor-pointer py-2 text-xl font-semibold">로그인 및 보안</summary>
        {open && <div className="mt-4 space-y-4">
            <p className="break-keep text-sm text-stone-700">사용할 수 있는 로그인 수단으로 접속한 뒤 다른 수단을 추가할 수 있습니다. 연결을 바꿔도 회원 정보와 크레딧은 유지됩니다.</p>
            {query.isPending && <p role="status">로그인 수단을 확인하고 있습니다.</p>}
            {query.isError && <p role="alert">{errorMessage(query.error)}</p>}
            {data && <>
                <ul className="divide-y divide-stone-200 border-y border-stone-200">
                    <li className="flex min-h-14 flex-wrap items-center justify-between gap-2 py-2">
                        <span>이메일과 비밀번호</span><span className="text-sm">{data.password ? "사용 가능" : "사용할 수 없음"}</span>
                    </li>
                    {data.methods.map(method => <li key={method.provider} className="flex min-h-14 flex-wrap items-center justify-between gap-2 py-2">
                        <span>{names[method.provider]} <span className="ml-2 text-sm text-stone-600">
                            {method.connected ? "연결됨" : "연결 안 됨"}</span></span>
                        {data.enabled && (method.connected ? method.unlinkAllowed : method.available) &&
                            <button className="ui-button-secondary" type="button" disabled={disabled}
                                onClick={() => void run(async valid => {
                                    const next = await createAccountIntent(method.connected ? "UNLINK" : "LINK", method.provider);
                                    if (!valid()) return;
                                    setChosen(next.id);
                                    await query.refetch();
                                })}>{names[method.provider]} {method.connected ? "해제" : "연결"}</button>}
                    </li>)}
                </ul>
                {!data.enabled && <p role="status">현재 로그인 수단 변경을 이용할 수 없습니다.</p>}
                {expired && !notice && <p role="status">재인증 시간이 지났습니다. 새 작업을 시작해 주세요.</p>}
                <p className="break-keep text-sm text-stone-600">마지막 수단은 해제할 수 없습니다. 모든 수단을 잃으면 자동으로 계정을 복구할 수 없습니다.</p>
                {active.length > 1 && <div className="flex flex-wrap gap-2" aria-label="대기 중 작업">
                    {active.map(intent => <button key={intent.id} className="ui-button-secondary" type="button"
                        aria-pressed={current?.id === intent.id} onClick={() => setChosen(intent.id)}>{label(intent)} 이어서</button>)}
                </div>}
                {data.enabled && current && <section className="space-y-3 rounded-lg border border-stone-200 p-3 sm:p-4" aria-label={label(current)}>
                    <h3 className="font-semibold">{label(current)}</h3>
                    {current.stage === "REAUTH_REQUIRED" && <>
                        <p className="break-keep text-sm">변경에 앞서 기존 로그인 수단으로 본인을 확인해 주세요.</p>
                        {data.password && <form className="space-y-2" onSubmit={event => {
                            event.preventDefault();
                            const form = event.currentTarget;
                            const password = String(new FormData(form).get("password") ?? "");
                            form.reset();
                            void run(async valid => {
                                await provePassword(current.id, password);
                                if (valid()) await query.refetch();
                            });
                        }}>
                            <label className="block text-sm" htmlFor="account-proof-password">현재 비밀번호</label>
                            <input id="account-proof-password" name="password" type="password" required
                                autoComplete="current-password" className="ui-input w-full" />
                            <button type="submit" className="ui-button" disabled={disabled}>비밀번호로 확인</button>
                        </form>}
                        {googleProof && <button type="button" className="ui-button-secondary" disabled={disabled}
                            onClick={() => startSocial(true, "GOOGLE")}>연결된 Google로 재인증</button>}
                        {!data.password && !googleProof && <p role="status" className="break-keep text-sm">
                            현재 사용할 수 있는 재인증 수단이 없습니다.</p>}
                    </>}
                    {current.stage === "PROVED" && current.operation === "LINK" && <button type="button" className="ui-button"
                        disabled={disabled} onClick={() => startSocial(false, current.provider)}>연결할 {names[current.provider]} 인증</button>}
                    {(current.stage.endsWith("_OAUTH") || current.stage.endsWith("_RUNNING")) &&
                        <p role="status" className="break-keep text-sm">공급자 인증을 기다리고 있습니다. 인증 창을 닫았다면 작업을 취소한 뒤 다시 시작해 주세요.</p>}
                    {awaitingConfirmation && <button type="button" className="ui-button" disabled={disabled}
                        onClick={() => dialog.current?.showModal()}>{label(current)} 확인</button>}
                    <button type="button" className="ui-button-secondary" disabled={disabled} onClick={() => void run(async valid => {
                        await stopAccountIntent(current.id);
                        if (valid()) {
                            setChosen("");
                            setNotice("작업을 취소했습니다.");
                            await query.refetch();
                        }
                    })}>작업 취소</button>
                </section>}
                {awaitingConfirmation && current && <dialog ref={dialog} aria-labelledby="security-confirm-title"
                    className="m-auto w-[calc(100%-2rem)] max-w-md space-y-4 rounded-xl bg-white p-5 text-stone-900 backdrop:bg-black/40">
                    <h3 id="security-confirm-title" className="font-semibold">{label(current)} 확인</h3>
                    <p className="break-keep text-sm">{current.operation === "LINK"
                        ? "방금 인증한 계정으로 이 회원 계정에 로그인할 수 있습니다."
                        : "이 수단으로 만든 세션과 출처를 알 수 없는 세션이 종료됩니다. 현재 세션도 종료되면 남아 있는 수단으로 다시 로그인해 주세요."}</p>
                    <div className="flex flex-wrap gap-2">
                        <button className="ui-button-secondary" type="button" onClick={() => dialog.current?.close()}>돌아가기</button>
                        <button className="ui-button" type="button" disabled={disabled} onClick={() => {
                            dialog.current?.close();
                            void run(async valid => {
                                if (current.operation === "UNLINK") await confirmUnlink(current.id);
                                else await confirmAccountIntent(current.id);
                                if (valid()) {
                                    await query.refetch();
                                    if (valid()) setNotice(label(current) + "을 완료했습니다.");
                                }
                            }, current.id);
                        }}>{label(current)} 확정</button>
                    </div>
                </dialog>}
            </>}
            <button className="ui-button-secondary" type="button" disabled={disabled}
                onClick={() => void query.refetch()}>최신 상태 확인</button>
            {busy && <p role="status">로그인 수단을 확인하고 있습니다.</p>}
            {notice && <p role="status">{notice}</p>}
            {error && <p role="alert" className="break-keep text-red-700">{error}</p>}
            <LoginSessions memberNo={memberNo} />
        </div>}
    </details>;
}
