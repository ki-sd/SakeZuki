"use client";

import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import Link from "next/link";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import Header from "@/components/layout/Header";
import { errorMessage, onboardingDestination, signupInfo, signupPolicy, socialSignup } from "@/app/api/auth";
import { formatPhone } from "@/commons/phone";

export default function SocialSignup() {
    const guard = useSessionGuard();
    const router = useRouter();
    const info = useQuery({ queryKey: ["social-signup-info"], queryFn: signupInfo, retry: false, staleTime: Infinity, gcTime: 0, refetchOnWindowFocus: false });
    const policy = useQuery({ queryKey: ["signup-policy"], queryFn: signupPolicy, retry: false });
    const naver = info.data?.provider === "NAVER";
    const providerName = naver ? "네이버" : info.data?.provider === "GOOGLE" ? "Google" : null;
    const signupEnabled = naver ? policy.data?.naverSignupEnabled : policy.data?.socialEnabled;
    const [termsAccepted, setTermsAccepted] = useState(false);
    const [privacyAccepted, setPrivacyAccepted] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [phone, setPhone] = useState("");
    async function submit(event: React.FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (busy || error || !termsAccepted || !privacyAccepted || !signupEnabled || !policy.data || !providerName) return;
        const data = new FormData(event.currentTarget);
        setBusy(true);
        const operation = socialSignup({
            name: String(data.get("name")).trim(),
            phone: phone || undefined,
            termsVersion: policy.data.termsVersion,
            privacyVersion: policy.data.privacyVersion,
            termsAccepted,
            privacyAccepted,
        });
        const valid = guard();
        try {
            await operation;
            if (valid()) router.replace(onboardingDestination("/account"));
        } catch (error) { if (valid()) setError(errorMessage(error)); }
        finally { if (valid()) setBusy(false); }
    }
    return <><Header /><main id="main-content" className="page-shell py-12">
        <section className="ui-panel mx-auto max-w-lg p-6 sm:p-9">
            <h1 className="break-keep text-2xl font-semibold sm:text-3xl">{providerName ? `${providerName} 회원가입` : "소셜 회원가입"}</h1>
            {info.isPending ? <p className="mt-8" role="status">가입 정보를 확인하고 있습니다…</p> : info.isError ?
                <div className="mt-8"><p role="alert">{errorMessage(info.error)}</p><Link href="/login" className="mt-5 inline-block underline">소셜 로그인 다시 시작</Link></div> :
                policy.isPending ? <p className="mt-8" role="status">가입 정책을 확인하고 있습니다.</p> : policy.isError || !signupEnabled || !providerName ?
                    <div className="mt-8"><p className="break-keep" role="alert">현재 신규 가입을 받지 않습니다. 기존 계정으로 로그인하거나 사케를 둘러볼 수 있습니다.</p><Link href="/login" className="mt-5 inline-block underline">로그인으로 돌아가기</Link></div> :
                <form method="post" onSubmit={submit} className="mt-8 flex flex-col gap-5">
                    {!naver && policy.data?.initialCreditOnSignup && <p className="text-sm text-stone-600">가입하면 첫 추천에 쓸 수 있는 무료 크레딧을 받습니다.</p>}
                    {!naver && policy.data?.initialCreditOnSignup === false && !policy.data.naverSignupEnabled &&
                        <p className="break-keep text-sm leading-6 text-stone-600">
                            Google 공개 베타는 0크레딧으로 시작합니다. 표시 이름, 취향과 이용 목적을 설정하고 고정 추천 예시 체험과 Turnstile 검증을 거쳐 온보딩을 완료하면 최초 10크레딧을 받습니다. 이전 가입 혜택이 있으면 지급이 제한될 수 있습니다.
                        </p>}
                    {info.data.email ? <label className="flex flex-col gap-2 text-sm">이메일<input className="ui-input" value={info.data.email} readOnly autoComplete="email" /></label> :
                        <p className="break-keep text-sm text-stone-600">이메일 없이 가입할 수 있습니다.</p>}
                    <label className="flex flex-col gap-2 text-sm">이름<input className="ui-input" name="name" defaultValue={info.data.name ?? ""} required maxLength={50} autoComplete="name" disabled={busy || !!error} /></label>
                    <div className="space-y-2">
                        <label className="flex flex-col gap-2 text-sm">전화번호<input className="ui-input" name="phone" type="tel" inputMode="numeric"
                            value={phone} onChange={event => setPhone(formatPhone(event.target.value))}
                            aria-describedby="signup-phone-note" pattern="[0-9]{3}-[0-9]{4}-[0-9]{4}" maxLength={13} placeholder="010-1234-5678"
                            autoComplete="tel-national" disabled={busy || !!error} /></label>
                        <p className="text-sm text-stone-600" id="signup-phone-note">선택 입력이며 인증되지 않습니다.</p>
                    </div>
                    <label className="flex items-start gap-2 text-sm"><input type="checkbox" checked={termsAccepted} onChange={e => setTermsAccepted(e.target.checked)} required />
                        <span><a className="underline" href={policy.data?.termsUrl} target="_blank" rel="noopener noreferrer">이용약관</a>에 동의합니다.</span></label>
                    <label className="flex items-start gap-2 text-sm"><input type="checkbox" checked={privacyAccepted} onChange={e => setPrivacyAccepted(e.target.checked)} required />
                        <span><a className="underline" href={policy.data?.privacyUrl} target="_blank" rel="noopener noreferrer">개인정보 처리방침</a>에 동의합니다.</span></label>
                    {error && <div role="alert" className="text-sm text-red-700"><p>{error}</p><Link href="/login" className="mt-3 inline-block underline">소셜 로그인 다시 시작</Link></div>}
                    <button className="ui-button" disabled={!termsAccepted || !privacyAccepted || busy || !!error}>{busy ? "가입 중…" : "가입 완료"}</button>
                </form>}
        </section>
    </main></>;
}
