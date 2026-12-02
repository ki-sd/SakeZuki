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

export default function LoginForm({ returnTo, oauthError }: { returnTo: string | null; oauthError: boolean }) {
    const guard = useSessionGuard();
    const router = useRouter();
    const email = useRef<HTMLInputElement>(null);
    const password = useRef<HTMLInputElement>(null);
    const pending = useRef(false);
    const ready = useSyncExternalStore(subscribeHydration, clientReady, serverReady);
    const policy = useQuery({ queryKey: ["signup-policy"], queryFn: signupPolicy, retry: false });
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState(oauthError ? "Google 로그인이 취소되었거나 실패했습니다. 다시 시도해 주세요." : "");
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
            <p className="text-xs font-medium tracking-widest text-stone-500">SAKEZUKI</p>
            <h1 id="login-title" className="mt-3 text-3xl font-semibold">로그인</h1>
            <p className="mt-3 text-sm text-stone-500">다시 만나 반갑습니다.</p>
            <form method="post" onSubmit={submit} className="mt-8">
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
            <Link href="/signup" className="ui-button-secondary mt-3 w-full justify-center">일반 회원가입</Link>
            <p className="mt-4 text-xs leading-6 text-stone-500">처음 이용하신다면 Google 인증 후 이름을 입력하고 약관에 동의해 가입할 수 있습니다. 기존 이메일 계정은 자동으로 연결되지 않습니다.</p>
            {policy.data?.demoEnabled && <section className="mt-6 space-y-3 border-t border-stone-200 pt-5" aria-labelledby="demo-title">
                <h2 id="demo-title" className="text-lg font-semibold">서비스 체험하기</h2>
                <p className="text-sm text-stone-600">회원가입 없이 AI 사케 추천 기능을 체험해 보세요.</p>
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
