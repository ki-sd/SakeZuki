"use client";

import { useEffect } from "react";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import Link from "next/link";
import Header from "@/components/layout/Header";
import { useAuth } from "@/components/auth/AuthProvider";
import { errorMessage } from "@/app/api/auth";
import { getAccount, getHistoryReceipt } from "@/app/api/account";
import { snapshotView } from "@/types/pairing";
import PairingResult from "./PairingResult";

export default function HistoryDetail({ id }: { id: string }) {
    const auth = useAuth(); const router = useRouter();
    const account = useQuery({ queryKey: ["account", auth.member?.memberNo], queryFn: getAccount, enabled: auth.status === "authenticated", retry: false });
    const query = useQuery({ queryKey: ["history-receipt", auth.member?.memberNo, id], queryFn: () => getHistoryReceipt(id), enabled: auth.status === "authenticated", retry: false, staleTime: 0, gcTime: 0 });
    useEffect(() => { if (auth.status === "anonymous") router.replace(`/login?returnTo=${encodeURIComponent(`/account/recommendations/${id}`)}`); }, [auth.status, id, router]);
    const result = auth.status === "authenticated" && query.data ? snapshotView(query.data.result) : null;
    return <><Header /><main id="main-content" className="page-shell space-y-7 py-10">
        <Link href="/account" className="text-sm underline underline-offset-4">마이페이지</Link>
        <header><h1 className="text-3xl font-semibold">이전 추천 결과</h1>
            {account.data && !account.data.demo && auth.status === "authenticated" && <p className="mt-3 text-sm font-medium">잔여 크레딧 {account.data.balance}개</p>}
            <p className="mt-4 text-sm leading-7 text-stone-600">이전에 받은 추천은 무료로 다시 볼 수 있습니다.</p>
            {query.data && auth.status === "authenticated" && <p className="mt-3 text-sm text-stone-500">추천 {new Date(query.data.completedAt * 1000).toLocaleString("ko-KR")} · 열람 만료 {new Date(query.data.expiresAt * 1000).toLocaleString("ko-KR")}</p>}</header>
        {query.isError ? <div role="alert" className="ui-state"><p>{errorMessage(query.error)}</p><p className="mt-3">다른 추천 기록은 마이페이지에서 확인할 수 있습니다.</p><button className="ui-button-secondary mt-4" onClick={() => query.refetch()}>기록 다시 확인</button></div> : !result ? <p role="status" className="ui-state">추천 기록을 확인하고 있습니다…</p> : <PairingResult result={result} />}
        <div className="flex flex-wrap gap-3"><Link className="ui-button-secondary" href="/examples">추천 예시</Link></div>
    </main></>;
}
