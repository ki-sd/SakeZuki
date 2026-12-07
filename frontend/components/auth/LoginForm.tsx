"use client";

import { useRef, useState, useSyncExternalStore } from "react";
import { useQuery } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import Link from "next/link";
import { useSessionGuard } from "./AuthProvider";
import Header from "@/components/layout/Header";
import { demoLogin, errorMessage, login, safeReturnTo, signupPolicy } from "@/app/api/auth";

// The server and the first hydration render both leave the credential controls disabled.
const subscribeHydration = () => () => {};
const clientReady = () => true;
const serverReady = () => false;

export default function LoginForm({ returnTo, oauthError, signupClosed }: { returnTo: string | null; oauthError: boolean; signupClosed: boolean }) {
    const guard = useSessionGuard();
    const router = useRouter();
    const email = useRef<HTMLInputElement>(null);
    const password = useRef<HTMLInputElement>(null);
    const pending = useRef(false);
    const ready = useSyncExternalStore(subscribeHydration, clientReady, serverReady);
    const policy = useQuery({ queryKey: ["signup-policy"], queryFn: signupPolicy, retry: false });
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState(oauthError ? "Google 로그인이 취소되었거나 실패했습니다. 다시 시도해 주세요." : "");
    const signupNotice = signupClosed || (policy.isSuccess && !policy.data.socialEnabled && !policy.data.emailEnabled);
    async function submit(event: React.FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (!ready || pending.current || !email.current || !password.current) return;
        pending.current = true;
        setBusy(true); setError("");
        const operation = login(email.current.value.trim(), password.current.value);
        const valid = guard();
        try {
            await operation;
            if (valid()) router.replace(safeReturnTo(returnTo));
        } catch (error) {
            if (valid()) setError(errorMessage(error));
        } finally {
            pending.current = false;
            setBusy(false);
        }
    }
    async function startDemo() {
        if (!ready || pending.current || !policy.data?.demoEnabled) return;
        pending.current = true;
        setBusy(true); setError("");
        const operation = demoLogin();
        const valid = guard();
        try {
            await operation;
            if (valid()) router.replace("/recommend");
        } catch (error) {
            if (valid()) setError(errorMessage(error));
        } finally {
            pending.current = false;
            setBusy(false);
        }
    }
    function google() {
        sessionStorage.setItem("authReturnTo", safeReturnTo(returnTo));
        // This route belongs to Spring Security and requires a full browser navigation.
        window.location.assign(new URL("/oauth2/authorization/google", window.location.origin).href);
    }
    return <><Header /><main id="main-content" className="page-shell py-12 sm:py-20">
        <section className="ui-panel mx-auto max-w-md p-6 sm:p-9" aria-labelledby="login-title">
            <h1 id="login-title" className="text-3xl font-semibold">로그인</h1>
            <form method="post" onSubmit={submit} className="mt-6">
                {/* Mount fresh controls when ready so password managers detect the enabled form. */}
                <fieldset key={ready ? "ready" : "waiting"} disabled={!ready || busy} className="flex flex-col gap-5">
                    {/* The login API reads the refs, so native form submission has no credential fields. */}
                    <label className="flex flex-col gap-2 text-sm">이메일<input className="ui-input" id="email" ref={email} type="email" autoComplete="username" maxLength={255} required /></label>
                    <label className="flex flex-col gap-2 text-sm">비밀번호<input className="ui-input" id="password" ref={password} type="password" autoComplete="current-password" maxLength={200} required /></label>
                    {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
                    <button type="submit" className="ui-button">{busy ? "로그인 중…" : "이메일로 로그인"}</button>
                </fieldset>
            </form>
            <div className="my-6 border-t border-stone-200" />
            <button type="button" onClick={google} disabled={busy} className="ui-button-secondary w-full">Google로 계속하기</button>
            {policy.data?.emailEnabled && <Link href="/signup" className="ui-button-secondary mt-3 w-full justify-center">일반 회원가입</Link>}
            {signupNotice ? <p role={signupClosed ? "alert" : "status"} className="mt-4 break-keep text-sm leading-6 text-stone-600">
                현재 신규 가입을 받지 않습니다. 기존 이메일 및 Google 계정은 로그인할 수 있습니다.
            </p> : policy.data?.socialEnabled && <p className="mt-4 text-sm leading-6 text-stone-600">
                처음이라면 Google로 가입할 수 있습니다.
            </p>}
            {policy.data?.demoEnabled && <section className="mt-6 space-y-3 border-t border-stone-200 pt-5" aria-labelledby="demo-title">
                <h2 id="demo-title" className="text-lg font-semibold">서비스 체험하기</h2>
                <p className="text-sm text-stone-600">가입 없이 24시간 동안 추천을 받아볼 수 있습니다.</p>
                <button type="button" className="ui-button-secondary" disabled={!ready || busy} onClick={startDemo}>체험용 계정으로 시작하기</button>
            </section>}
            <nav aria-label="서비스 안내" className="mt-6 flex flex-wrap gap-4 text-sm underline underline-offset-4">
                <Link href="/sake">사케 둘러보기</Link>
                <Link href="/terms">이용약관</Link>
                <Link href="/privacy">개인정보 처리방침</Link>
            </nav>
        </section>
    </main></>;
}
