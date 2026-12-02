"use client";

import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import Link from "next/link";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import Header from "@/components/layout/Header";
import { errorMessage, signupInfo, signupPolicy, socialSignup } from "@/app/api/auth";
import { formatPhone } from "@/commons/phone";

export default function SocialSignup() {
    const guard = useSessionGuard();
    const router = useRouter();
    const info = useQuery({ queryKey: ["social-signup-info"], queryFn: signupInfo, retry: false, staleTime: Infinity, gcTime: 0, refetchOnWindowFocus: false });
    const policy = useQuery({ queryKey: ["signup-policy"], queryFn: signupPolicy, retry: false });
    const [termsAccepted, setTermsAccepted] = useState(false);
    const [privacyAccepted, setPrivacyAccepted] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [phone, setPhone] = useState("");
    async function submit(event: React.FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (busy || error || !termsAccepted || !privacyAccepted || !policy.data?.enabled) return;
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
            if (valid()) router.replace("/account");
        } catch (error) { if (valid()) setError(errorMessage(error)); }
        finally { if (valid()) setBusy(false); }
    }
    return <><Header /><main id="main-content" className="page-shell py-12">
        <section className="ui-panel mx-auto max-w-lg p-6 sm:p-9">
            <h1 className="text-3xl font-semibold">가입을 마무리해 주세요</h1>
            <p className="mt-3 text-sm text-stone-500">Google 이메일과 사용할 이름으로 가입합니다. 가입 후 사케 정보를 바로 이용할 수 있습니다. 가입 시 최초 무료 크레딧을 받을 수 있습니다.</p>
            {info.isPending ? <p className="mt-8" role="status">가입 정보를 확인하고 있습니다…</p> : info.isError ?
                <div className="mt-8"><p role="alert">{errorMessage(info.error)}</p><Link href="/login" className="mt-5 inline-block underline">Google 로그인 다시 시작</Link></div> :
                policy.isPending ? <p className="mt-8" role="status">가입 정책을 확인하고 있습니다.</p> : policy.isError || !policy.data?.enabled ?
                    <p className="mt-8" role="alert">회원가입 약관을 준비 중입니다. 기존 계정 로그인과 사케 탐색은 이용할 수 있습니다.</p> :
                <form method="post" onSubmit={submit} className="mt-8 flex flex-col gap-5">
                    <label className="flex flex-col gap-2 text-sm">이메일<input className="ui-input" value={info.data.email} readOnly autoComplete="email" /></label>
                    <label className="flex flex-col gap-2 text-sm">이름<input className="ui-input" name="name" defaultValue={info.data.name} required maxLength={50} autoComplete="name" disabled={busy || !!error} /></label>
                    <div className="space-y-2">
                        <label className="flex flex-col gap-2 text-sm">전화번호<input className="ui-input" name="phone" type="tel" inputMode="numeric"
                            value={phone} onChange={event => setPhone(formatPhone(event.target.value))}
                            aria-describedby="signup-phone-note" pattern="[0-9]{3}-[0-9]{4}-[0-9]{4}" maxLength={13} placeholder="010-1234-5678"
                            autoComplete="tel-national" disabled={busy || !!error} /></label>
                        <p className="text-sm text-stone-600" id="signup-phone-note">선택 입력입니다. 현재는 인증되지 않으며 추후 본인확인에 사용할 수 있습니다.</p>
                    </div>
                    <label className="flex items-start gap-2 text-sm"><input type="checkbox" checked={termsAccepted} onChange={e => setTermsAccepted(e.target.checked)} required />
                        <span><a className="underline" href={policy.data.termsUrl} target="_blank" rel="noopener noreferrer">이용약관</a>에 동의합니다.</span></label>
                    <label className="flex items-start gap-2 text-sm"><input type="checkbox" checked={privacyAccepted} onChange={e => setPrivacyAccepted(e.target.checked)} required />
                        <span><a className="underline" href={policy.data.privacyUrl} target="_blank" rel="noopener noreferrer">개인정보 처리방침</a>에 동의합니다.</span></label>
                    {error && <div role="alert" className="text-sm text-red-700"><p>{error}</p><Link href="/login" className="mt-3 inline-block underline">정보를 확인한 뒤 Google 로그인 다시 시작</Link></div>}
                    <button className="ui-button" disabled={!termsAccepted || !privacyAccepted || busy || !!error}>{busy ? "가입 중…" : "가입 완료"}</button>
                </form>}
        </section>
    </main></>;
}
