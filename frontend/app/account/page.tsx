"use client";

import { useEffect, useState } from "react";
import { useRouter } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import Link from "next/link";
import CreditBalances from "@/components/credit/CreditBalances";
import LoginSecurity from "@/components/account/LoginSecurity";
import Header from "@/components/layout/Header";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import { errorMessage } from "@/app/api/auth";
import { getAccount, getHistory, getLedger, startVerification } from "@/app/api/account";

import { getOnboarding, purposes, tastes } from "@/app/api/onboarding";
import { getMemberFeatures, memberFeaturesKey } from "@/app/api/memberFeatures";
import { readWithdrawalOAuth } from "@/components/account/withdrawalOAuth";

const date = (epoch: number) => new Date(epoch * 1000).toLocaleString("ko-KR");
const kinds: Record<string, string> = { GRANT: "최초 무료 지급", RESERVE: "추천 예약", COMMIT: "추천 완료", REFUND: "예약 복구", EXPIRE: "무료 크레딧 만료" };
export default function AccountPage() {
    const { status, member } = useAuth(); const guard = useSessionGuard(); const router = useRouter();
    const [page, setPage] = useState(0); const [ledgerPage, setLedgerPage] = useState(0);
    const [consent, setConsent] = useState(false); const [busy, setBusy] = useState(false); const [error, setError] = useState("");
    const enabled = status === "authenticated";
    const features = useQuery({ queryKey: memberFeaturesKey, queryFn: getMemberFeatures, enabled, retry: false });
    const restricted = !!member?.onboardingRequired;
    // 회원과 페이지를 모두 키에 넣어 계정 전환 때 다른 사람의 기록이 재사용되지 않게 한다.
    const account = useQuery({ queryKey: ["account", member?.memberNo], queryFn: getAccount, enabled, retry: false });
    const history = useQuery({ queryKey: ["history", member?.memberNo, page], queryFn: () => getHistory(page), enabled: enabled && !restricted, retry: false });
    const ledger = useQuery({ queryKey: ["ledger", member?.memberNo, ledgerPage], queryFn: () => getLedger(ledgerPage), enabled: enabled && !restricted && !!account.data && !account.data.demo, retry: false });
    const profile = useQuery({ queryKey: ["onboarding", member?.memberNo], queryFn: getOnboarding,
        enabled: enabled && !!account.data && !account.data.demo, retry: false });
    useEffect(() => { if (status === "anonymous") router.replace("/login?returnTo=%2Faccount"); }, [status, router]);
    useEffect(() => {
        if (!member || window.location.hash !== "#login-security" || !readWithdrawalOAuth(member.memberNo)) return;
        const failed = new URLSearchParams(window.location.search).get("security") === "oauth-error";
        router.replace("/account/withdrawal" + (failed ? "?reauth-error=1" : ""));
    }, [member, router]);
    async function verify() {
        if (!account.data || !consent || busy) return;
        setBusy(true); setError("");
        const valid = guard();
        try {
            const challenge = await startVerification(account.data);
            if (!valid()) return;
            sessionStorage.setItem("sakezuki-verification", challenge.requestId);
            window.location.assign(challenge.redirectUrl);
        } catch (error) { if (valid()) setError(errorMessage(error)); }
        finally { setBusy(false); }
    }
    return <><Header /><main id="main-content" className="page-shell space-y-6 py-8 sm:py-12">
        <h1 className="text-3xl font-semibold">마이페이지</h1>
        {!enabled ? <p role="status" className="ui-state">로그인 상태를 확인하고 있습니다.</p> : <>
            <section className="ui-panel p-6 sm:p-8" aria-labelledby="account-title">
                <h2 id="account-title" className="text-xl font-semibold">회원 정보</h2>
                {account.data && !account.data.demo && <><p className="mt-4 break-words">{profile.data?.displayName || account.data.name || "회원"}</p>
                    {member?.email && <p className="mt-2 break-all text-sm">{member.email}</p>}
                    <p className="mt-2 text-sm text-stone-500">{member?.roles.includes("ROLE_ADMIN") ? "관리자" : "일반 회원"}</p></>}
                {account.data && !account.data.demo && <div className="mt-4 space-y-2">
                    <p className="break-keep text-sm text-stone-600">
                        {profile.isError ? "취향 설정을 불러오지 못했습니다." :
                            profile.isPending ? "취향 설정을 확인하는 중입니다." :
                            profile.data?.taste ? tastes[profile.data.taste] : "취향 미설정"}
                        {profile.data?.purpose && ` · ${purposes[profile.data.purpose]}`}
                    </p>
                    {profile.data?.taste && <p className="text-sm text-stone-600">
                        {profile.data.personalization ? "개인화 추천에 취향 사용 동의" : "개인화 추천 사용 안 함"}
                    </p>}
                    <Link href="/onboarding" className="ui-button-secondary">
                        {restricted ? "온보딩 계속하기" : "프로필과 취향 수정"}
                    </Link>
                </div>}
                {account.isPending ? <p role="status" className="mt-5">회원 정보를 불러오는 중…</p> : account.isError ?
                    <div role="alert" className="mt-5"><p>{errorMessage(account.error)}</p><button className="ui-button-secondary mt-3" onClick={() => account.refetch()}>회원 정보 다시 불러오기</button></div> : account.data && (account.data.demo ?
                    <p className="mt-5 font-semibold">무료 체험 계정</p> : <>
                        <div className="my-5 border-y border-stone-200 py-4">
                            {account.data.credits ? <CreditBalances credits={account.data.credits} /> :
                                <><p className="text-2xl font-semibold">잔여 크레딧 {account.data.balance}개</p>
                            <p className="mt-3 text-sm leading-7 text-stone-600">{restricted ? "최종 검증을 마치면 추천을 이용할 수 있습니다." : "새 추천은 1크레딧이 필요합니다."}</p>
                            {!restricted && account.data.balance === 0 && <p className="mt-2 text-sm">크레딧이 부족합니다. 유료 충전은 아직 이용할 수 없습니다.</p>}</>}
                        </div>
                        {!restricted && <><p className="font-medium">{account.data.verified ? "본인확인·성인확인 완료" : "본인확인·성인확인 미완료"}</p>
                        {!account.data.verified && (account.data.verificationAvailable ? <div className="mt-4 space-y-3">
                            <p className="text-sm text-stone-600">본인확인은 선택 사항입니다. 이미 받은 최초 무료 크레딧은 다시 지급되지 않습니다.</p>
                            <label className="flex items-start gap-2 text-sm"><input type="checkbox" checked={consent} onChange={e => setConsent(e.target.checked)} />
                                <span><a href={account.data.termsUrl} target="_blank" rel="noopener noreferrer" className="underline">이용약관</a> 및 <a href={account.data.privacyUrl} target="_blank" rel="noopener noreferrer" className="underline">개인정보 처리방침</a>에 동의합니다.</span></label>
                            <button className="ui-button" disabled={!consent || busy} onClick={verify}>본인확인 시작</button>
                        </div> : !account.data.credits?.initialBenefitLimited && <p className="mt-2 text-sm text-stone-600">지급받은 무료 크레딧은 본인확인 없이 쓸 수 있습니다.</p>)}</>}
                    </>)}
                <div className="mt-6 flex flex-wrap gap-3">
                    {!restricted && <Link href="/account/submissions" className="ui-button-secondary">내 사케 제보</Link>}
                    <Link href="/examples" className="ui-button-secondary">추천 예시</Link>
                    {!restricted && <Link href="/recommend" className="ui-button-secondary">추천받기</Link>}
                    {!restricted && profile.data?.purpose === "EXPLORING" &&
                        <Link href="/sake" className="ui-button-secondary">새로운 사케 둘러보기</Link>}
                </div>
            </section>
            {member && account.data && !account.data.demo && <LoginSecurity key={member.memberNo} memberNo={member.memberNo} />}
            {account.data && !account.data.demo && features.data?.withdrawal && <section className="ui-panel space-y-3 p-6 sm:p-8" aria-labelledby="account-management-title">
                <h2 id="account-management-title" className="text-xl font-semibold">계정 관리</h2>
                <Link href="/account/withdrawal" className="ui-button-secondary text-red-800">회원 탈퇴</Link>
            </section>}
            {!restricted && <section className="ui-panel p-6 sm:p-8" aria-labelledby="history-title">
                <h2 id="history-title" className="text-xl font-semibold">최근 추천 기록</h2><p className="mt-3 text-sm leading-7 text-stone-600">받은 추천은 {account.data?.historyDays ?? 30}일 동안 무료로 다시 볼 수 있습니다.</p>
                {history.isError && <div role="alert" className="mt-4"><p>{errorMessage(history.error)}</p><button className="ui-button-secondary mt-3" onClick={() => history.refetch()}>기록 다시 불러오기</button></div>}
                {history.isPending ? <p role="status" className="mt-5">기록을 불러오는 중…</p> : history.data?.length === 0 ? <p className="mt-5 text-sm text-stone-600">아직 볼 수 있는 추천 기록이 없습니다.</p> :
                    <ul className="mt-5 divide-y divide-stone-200">{history.data?.map(item => <li key={item.id} className="flex flex-wrap items-center justify-between gap-4 py-5">
                        <div className="min-w-0"><p className="text-xs text-stone-500">{item.kind === "SAKE" ? "음식 → 사케" : "사케 → 음식"}</p><h3 className="mt-2 break-words font-medium">{item.inputLabel || item.inputValue}</h3>
                            <p className="mt-2 text-xs leading-6 text-stone-500">추천 {date(item.completedAtEpoch)}<br />열람 만료 {date(item.expiresAtEpoch)}</p></div>
                        <Link className="ui-button-secondary" href={`/account/recommendations/${item.id}`}>결과 다시 보기</Link>
                    </li>)}</ul>}
                <nav aria-label="추천 기록 페이지" className="mt-5 flex items-center gap-4 text-sm"><button className="ui-button-secondary disabled:opacity-40" disabled={page === 0 || history.isFetching} onClick={() => setPage(page - 1)}>이전 기록</button>
                    <span>{page + 1}페이지</span><button className="ui-button-secondary disabled:opacity-40" disabled={(history.data?.length ?? 0) < 30 || history.isFetching} onClick={() => setPage(page + 1)}>다음 기록</button></nav>
            </section>}
            {!restricted && account.data?.demo !== true && <section className="ui-panel p-6 sm:p-8" aria-labelledby="ledger-title"><h2 id="ledger-title" className="text-xl font-semibold">크레딧 이용 내역</h2>
                <p className="mt-3 text-sm leading-7 text-stone-600">추천 요청에 실패하면 사용한 크레딧이 복구됩니다. 유효기간이 지난 무료 크레딧은 즉시 만료됩니다.</p>
                {ledger.isError && <div role="alert" className="mt-4"><p>{errorMessage(ledger.error)}</p><button className="ui-button-secondary mt-3" onClick={() => ledger.refetch()}>이용 내역 다시 확인</button></div>}
                {ledger.isPending && <p role="status" className="mt-4">이용 내역을 불러오는 중…</p>}
                {ledger.data?.length === 0 && <p className="mt-5 text-sm text-stone-500">아직 지급·이용 내역이 없습니다.</p>}
                <ul className="mt-4 divide-y divide-stone-200">{ledger.data?.map(entry => <li key={entry.id} className="flex flex-wrap justify-between gap-3 py-4 text-sm">
                    <div><p>{kinds[entry.kind] ?? "크레딧 거래"}</p><p className="mt-1 text-xs text-stone-500">{date(entry.createdAtEpoch)}</p></div><span>{entry.delta > 0 ? "+" : ""}{entry.delta} · 잔액 {entry.balanceAfter}</span>
                </li>)}</ul>
                <nav aria-label="크레딧 내역 페이지" className="mt-5 flex items-center gap-4 text-sm"><button className="ui-button-secondary disabled:opacity-40" disabled={ledgerPage === 0 || ledger.isFetching} onClick={() => setLedgerPage(ledgerPage - 1)}>이전 내역</button>
                    <span>{ledgerPage + 1}페이지</span><button className="ui-button-secondary disabled:opacity-40" disabled={(ledger.data?.length ?? 0) < 50 || ledger.isFetching} onClick={() => setLedgerPage(ledgerPage + 1)}>다음 내역</button></nav>
            </section>}
        </>}
        {error && <p role="alert" className="text-red-700">{error}</p>}
    </main></>;
}
