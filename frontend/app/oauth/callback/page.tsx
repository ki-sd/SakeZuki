"use client";

import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import Link from "next/link";
import Header from "@/components/layout/Header";
import { authStore, completeOAuth, errorMessage, finishDestination, onboardingDestination } from "@/app/api/auth";

export default function OAuthCallback() {
    const router = useRouter();
    const [error, setError] = useState("");
    useEffect(() => {
        let active = true;
        const operation = completeOAuth();
        const generation = authStore.snapshot().generation;
        const valid = () => active && generation === authStore.snapshot().generation;
        operation.then(() => { if (valid()) router.replace(onboardingDestination(finishDestination())); })
            .catch(error => { if (valid()) setError(errorMessage(error)); });
        return () => { active = false; };
    }, [router]);
    return <><Header /><main id="main-content" className="page-shell py-16"><div className="ui-state" role="status">
        {error ? <><p role="alert">{error}</p><Link href="/login" className="mt-5 inline-block underline">다시 로그인</Link></> : "소셜 로그인 중…"}
    </div></main></>;
}
