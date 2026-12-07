"use client";

import { useState } from "react";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import Header from "@/components/layout/Header";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import { emailSignup, errorMessage, signupPolicy } from "@/app/api/auth";
import Link from "next/link";

export default function SignupPage() {
    const policy = useQuery({ queryKey: ["signup-policy"], queryFn: signupPolicy, retry: false });
    const guard = useSessionGuard();
    const router = useRouter();
    const [email, setEmail] = useState("");
    const [name, setName] = useState("");
    const [password, setPassword] = useState("");
    const [passwordConfirmation, setPasswordConfirmation] = useState("");
    const [phone, setPhone] = useState("");
    const [termsAccepted, setTerms] = useState(false);
    const [privacyAccepted, setPrivacy] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");

    async function submit(event: React.FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (busy || !policy.data?.emailEnabled || !termsAccepted || !privacyAccepted) return;
        if (password !== passwordConfirmation || new TextEncoder().encode(password).length > 72) {
            setError("비밀번호 확인 및 UTF-8 72바이트 제한을 확인해 주세요.");
            return;
        }
        setBusy(true);
        setError("");
        const operation = emailSignup({ email, name, password, passwordConfirmation, phone: phone.trim() || undefined,
            termsVersion: policy.data.termsVersion, privacyVersion: policy.data.privacyVersion, termsAccepted, privacyAccepted });
        const valid = guard();
        try {
            await operation;
            if (valid()) router.replace("/account");
        } catch (error) {
            if (valid()) setError(errorMessage(error));
        } finally {
            setBusy(false);
            setPassword("");
            setPasswordConfirmation("");
        }
    }

    return <><Header /><main id="main-content" className="page-shell py-12">
        <section className="ui-panel mx-auto max-w-lg p-6 sm:p-9">
            <h1 className="text-3xl font-semibold">이메일 회원가입</h1>
            {policy.isPending ? <p className="mt-5" role="status">가입 정책을 확인하고 있습니다.</p> : !policy.data?.emailEnabled ?
                <p className="mt-5 break-keep" role="alert">현재 이메일 신규 가입을 받지 않습니다. 기존 계정은 로그인할 수 있습니다.</p> :
                <form method="post" onSubmit={submit} className="mt-6">
                    {/* Credential controls have no native form names. */}
                    <fieldset disabled={busy} className="flex flex-col gap-4">
                        <label className="flex flex-col gap-2 text-sm">이메일<input className="ui-input" type="email" autoComplete="email" required maxLength={255} value={email} onChange={e => setEmail(e.target.value)} /></label>
                        <label className="flex flex-col gap-2 text-sm">이름<input className="ui-input" autoComplete="name" required maxLength={50} value={name} onChange={e => setName(e.target.value)} /></label>
                        <label className="flex flex-col gap-2 text-sm">비밀번호<input className="ui-input" type="password" autoComplete="new-password" required minLength={8} maxLength={72} value={password} onChange={e => setPassword(e.target.value)} /></label>
                        <label className="flex flex-col gap-2 text-sm">비밀번호 확인<input className="ui-input" type="password" autoComplete="new-password" required minLength={8} maxLength={72} value={passwordConfirmation} onChange={e => setPasswordConfirmation(e.target.value)} /></label>
                        <label className="flex flex-col gap-2 text-sm">전화번호 (선택)<input className="ui-input" type="tel" autoComplete="tel" maxLength={20} value={phone} onChange={e => setPhone(e.target.value)} aria-describedby="phone-help" /></label>
                        <p id="phone-help" className="text-sm text-stone-600">입력한 전화번호는 인증하지 않습니다.</p>
                        <label className="flex items-start gap-2 text-sm"><input type="checkbox" required checked={termsAccepted} onChange={e => setTerms(e.target.checked)} /><span><a href={policy.data.termsUrl} target="_blank" rel="noopener noreferrer" className="underline">이용약관</a>에 동의합니다.</span></label>
                        <label className="flex items-start gap-2 text-sm"><input type="checkbox" required checked={privacyAccepted} onChange={e => setPrivacy(e.target.checked)} /><span><a href={policy.data.privacyUrl} target="_blank" rel="noopener noreferrer" className="underline">개인정보 처리방침</a>에 동의합니다.</span></label>
                        {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
                        <button className="ui-button" disabled={!termsAccepted || !privacyAccepted}>{busy ? "가입 중…" : "가입 완료"}</button>
                    </fieldset>
                </form>}
            <Link href="/login" className="mt-5 inline-block underline">로그인으로 돌아가기</Link>
        </section>
    </main></>;
}
