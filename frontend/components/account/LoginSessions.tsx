"use client";

import { useEffect, useRef, useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { readLoginSessions, revokeLoginSession, revokeLoginSessions, type LoginSession } from "@/app/api/loginSessions";
import { errorMessage, watchSessionListChanges } from "@/app/api/auth";
import { useSessionGuard } from "@/components/auth/AuthProvider";

const browsers: Record<string, string> = { CHROME: "Chrome", EDGE: "Edge", FIREFOX: "Firefox", SAFARI: "Safari", OPERA: "Opera", SAMSUNG: "삼성 인터넷" };
const systems: Record<string, string> = { WINDOWS: "Windows", MACOS: "macOS", IOS: "iOS", ANDROID: "Android", LINUX: "Linux", CHROMEOS: "ChromeOS" };
const methods: Record<string, string> = { PASSWORD: "이메일과 비밀번호", GOOGLE: "Google", NAVER: "네이버", DEMO: "무료 체험" };
const date = new Intl.DateTimeFormat("ko-KR", { dateStyle: "short", timeStyle: "short" });
const unknown = "알 수 없음";

type Action = { kind: "single"; session: LoginSession; current: boolean } | { kind: "others" | "all" };

function description(session: LoginSession) {
    const browser = browsers[session.browser];
    const os = systems[session.operatingSystem];
    return browser || os ? `${browser ?? unknown} · ${os ?? unknown}` : "브라우저·운영체제 알 수 없음";
}

function DateValue({ epoch }: { epoch: number | null }) {
    if (epoch === null) return unknown;
    const value = new Date(epoch * 1000);
    return <time dateTime={value.toISOString()}>{date.format(value)}</time>;
}

function SessionDetails({ session }: { session: LoginSession }) {
    return <div className="min-w-0 space-y-1">
        <p className="font-medium text-stone-900">{description(session)}</p>
        <p className="text-sm text-stone-700">{methods[session.loginMethod] ?? unknown}</p>
        <dl className="grid grid-cols-[auto_1fr] gap-x-3 gap-y-1 text-sm text-stone-600">
            <dt>로그인</dt><dd><DateValue epoch={session.createdAt} /></dd>
            <dt>최근 갱신</dt><dd><DateValue epoch={session.lastRefreshAt} /></dd>
            <dt>만료 예정</dt><dd><DateValue epoch={session.expiresAt} /></dd>
        </dl>
    </div>;
}

export default function LoginSessions({ memberNo }: { memberNo: number }) {
    const guard = useSessionGuard();
    const heading = useRef<HTMLHeadingElement>(null);
    const dialog = useRef<HTMLDialogElement>(null);
    const inFlight = useRef(false);
    const [action, setAction] = useState<Action | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const query = useQuery({ queryKey: ["login-sessions", memberNo], queryFn: readLoginSessions, retry: false });
    const { refetch } = query;
    const sessions = query.data;
    useEffect(() => watchSessionListChanges(() => { void refetch(); }), [refetch]);

    function choose(next: Action) {
        setAction(next);
        dialog.current?.showModal();
    }

    async function revoke() {
        if (!action || inFlight.current) return;
        dialog.current?.close();
        inFlight.current = true;
        setBusy(true); setError(""); setNotice("");
        const valid = guard();
        try {
            const change = await (action.kind === "single" ? revokeLoginSession(action.session.id) : revokeLoginSessions(action.kind === "all"));
            if (!valid()) return;
            await refetch();
            if (!valid()) return;
            setNotice(change.revoked ? "선택한 로그인 세션을 종료했습니다." : "종료할 로그인 세션이 없습니다.");
            heading.current?.focus();
        } catch (failure) {
            if (!valid()) return;
            await refetch();
            if (valid()) setError("로그아웃 결과를 확인하지 못했습니다. " + errorMessage(failure));
        } finally {
            inFlight.current = false;
            if (valid()) setBusy(false);
        }
    }

    const title = action?.kind === "all" ? "모든 세션 로그아웃" : action?.kind === "others" ? "다른 모든 세션 로그아웃"
        : action?.kind === "single" && action.current ? "현재 세션 로그아웃" : "선택한 세션 로그아웃";
    const willSignOut = action?.kind === "all" || action?.kind === "single" && action.current;
    return <section className="space-y-4 border-t border-stone-200 pt-5" aria-labelledby="login-sessions-title">
        <div className="space-y-1">
            <h3 id="login-sessions-title" ref={heading} tabIndex={-1} className="text-lg font-semibold">로그인된 세션</h3>
            <p className="break-keep text-sm text-stone-600">브라우저와 운영체제는 로그인 때의 추정값입니다. 한 기기에서 여러 세션을 사용할 수 있습니다.</p>
        </div>
        {query.isPending && <p role="status">로그인 세션을 확인하고 있습니다.</p>}
        {query.isError && <p role="alert" className="text-sm text-red-700">로그인 세션을 불러오지 못했습니다. {errorMessage(query.error)}</p>}
        {sessions && !query.isError && <>
            <h4 className="text-sm font-semibold">현재 로그인 세션</h4>
            <div className="flex flex-wrap items-start justify-between gap-3">
                <SessionDetails session={sessions.current} />
                <button type="button" className="ui-button-secondary min-h-11" disabled={busy}
                    onClick={() => choose({ kind: "single", session: sessions.current, current: true })}>현재 세션 로그아웃</button>
            </div>
            <h4 className="border-t border-stone-200 pt-4 text-sm font-semibold">다른 로그인 세션</h4>
            {sessions.others.length ? <ul className="divide-y divide-stone-200">{sessions.others.map(session =>
                <li key={session.id} className="flex flex-wrap items-start justify-between gap-3 py-2">
                    <SessionDetails session={session} />
                    <button type="button" className="ui-button-secondary min-h-11" disabled={busy}
                        aria-label={`${description(session)} 세션 로그아웃`}
                        onClick={() => choose({ kind: "single", session, current: false })}>세션 로그아웃</button>
                </li>)}</ul> : <p className="text-sm text-stone-600">다른 로그인 세션이 없습니다.</p>}
            <div className="flex flex-wrap gap-2">
                <button type="button" className="ui-button-secondary min-h-11" disabled={busy || !sessions.others.length}
                    onClick={() => choose({ kind: "others" })}>다른 모든 세션 로그아웃</button>
                <button type="button" className="ui-button-secondary min-h-11" disabled={busy}
                    onClick={() => choose({ kind: "all" })}>모든 세션 로그아웃</button>
            </div>
        </>}
        <button type="button" className="ui-button-secondary min-h-11" disabled={busy || query.isFetching}
            onClick={() => void refetch()}>세션 목록 새로고침</button>
        {busy && <p role="status">로그아웃을 처리하고 있습니다.</p>}
        {notice && <p role="status">{notice}</p>}
        {error && <p role="alert" className="break-keep text-sm text-red-700">{error}</p>}
        <dialog ref={dialog} aria-labelledby="session-confirm-title" aria-describedby="session-confirm-description"
            className="m-auto w-[calc(100%-2rem)] max-w-md space-y-4 rounded-xl bg-white p-5 text-stone-900 backdrop:bg-black/40">
            <h4 id="session-confirm-title" className="font-semibold">{title}</h4>
            <p id="session-confirm-description" className="break-keep text-sm">{willSignOut
                ? "이 탭에서도 로그아웃됩니다. 계속 이용하려면 다시 로그인해야 합니다."
                : action?.kind === "single" ? `${description(action.session)}의 로그인 세션을 종료합니다.`
                    : "현재 세션을 유지하고 나머지 로그인 세션을 종료합니다."}</p>
            <div className="flex flex-wrap gap-2">
                <button type="button" className="ui-button-secondary min-h-11" onClick={() => dialog.current?.close()}>돌아가기</button>
                <button type="button" className="ui-button min-h-11" onClick={() => void revoke()}>로그아웃 확인</button>
            </div>
        </dialog>
    </section>;
}
