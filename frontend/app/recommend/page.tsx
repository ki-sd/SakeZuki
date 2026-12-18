"use client";

import { Suspense, useCallback, useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import CreditApprovalDialog from "@/components/credit/CreditApprovalDialog";
import CreditBalances from "@/components/credit/CreditBalances";
import { changedCreditApproval } from "@/app/api/recommend";
import Header from "@/components/layout/Header";
import PairingResult, { ProductFacts } from "@/components/recommend/PairingResult";
import SakeImage from "@/components/sake/SakeImage";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import { errorMessage } from "@/app/api/auth";
import { getAccount, type Account, type CreditApproval, type CreditSummary, type History } from "@/app/api/account";
import { prepareRecommendation, requestNewRecommendation } from "@/app/api/recommendation-flow";
import { getSakeDetail, searchSake } from "@/app/api/sake";
import { snapshotView, type RecommendationInput, type Snapshot } from "@/types/pairing";
import type { SakeSearchItem } from "@/types/sake";

export default function RecommendPage() {
    const { generation } = useAuth();
    return <Suspense fallback={<><Header /><main id="main-content" className="page-shell py-10"><p role="status">추천 화면을 불러오는 중…</p></main></>}><RecommendContent key={generation} /></Suspense>;
}
function RecommendContent() {
    const guard = useSessionGuard();
    const params = useSearchParams(); const auth = useAuth(); const queryClient = useQueryClient();
    const query = params.toString();
    const loginHref = `/login?returnTo=${encodeURIComponent(query ? `/recommend?${query}` : "/recommend")}`;
    const initialNo = Number(params.get("sakeNo"));
    const validNo = Number.isSafeInteger(initialNo) && initialNo > 0;
    const [mode, setMode] = useState<"SAKE" | "FOOD">(validNo ? "FOOD" : "SAKE");
    const [food, setFood] = useState(params.get("food") ?? "");
    const [search, setSearch] = useState("");
    const [selected, setSelected] = useState<SakeSearchItem | null>(null);
    const [busy, setBusy] = useState(false); const busyRef = useRef(false);
    const [error, setError] = useState("");
    const [completed, setCompleted] = useState<{ owner: number | undefined; result: Snapshot } | null>(null);
    const [duplicate, setDuplicate] = useState<{ previous: History; condition: RecommendationInput; owner: number | undefined } | null>(null);
    const [confirmation, setConfirmation] = useState<{ input: RecommendationInput; credits: CreditSummary; message?: string } | null>(null);
    const notice = useRef<HTMLElement>(null);
    const failure = useRef<HTMLDivElement>(null);
    const submitButton = useRef<HTMLButtonElement>(null);
    const confirmationTrigger = useRef<HTMLElement | null>(null);
    const restoreFocus = useCallback(() => {
        const trigger = confirmationTrigger.current;
        if (trigger?.isConnected && !trigger.matches(":disabled")) trigger.focus();
        else submitButton.current?.focus();
    }, []);
    const account = useQuery({ queryKey: ["account", auth.member?.memberNo], queryFn: getAccount, enabled: auth.status === "authenticated", retry: false });
    const initial = useQuery({ queryKey: ["sakeDetail", initialNo], queryFn: () => getSakeDetail(initialNo), enabled: validNo, retry: false });
    const initialSake: SakeSearchItem | null = initial.data ? { no: initial.data.no, nameKo: initial.data.nameKo, nameJa: initial.data.nameJa, imageUrl: initial.data.imageUrl } : null;
    const current = selected ?? initialSake;
    const selectedDetail = useQuery({ queryKey: ["sakeDetail", current?.no], queryFn: () => getSakeDetail(current!.no), enabled: mode === "FOOD" && !!current, retry: false, staleTime: 60000 });
    const searchQuery = useQuery({ queryKey: ["sakeSearch", search], queryFn: () => searchSake(search.trim()), enabled: mode === "FOOD" && search.trim().length >= 2 && !selected && !validNo, staleTime: 30000, retry: false });
    const free = account.data?.demo === true || account.data?.creditExempt === true;
    const allowed = auth.status === "authenticated" && !!(account.data?.recommendationEnabled ?? account.data?.verified);
    const currentDuplicate = duplicate?.owner === auth.member?.memberNo ? duplicate : null;
    const result = completed?.owner === auth.member?.memberNo ? completed?.result : null;
    useEffect(() => { if (currentDuplicate) notice.current?.focus(); }, [currentDuplicate]);
    useEffect(() => { if (error) failure.current?.focus(); }, [error]);
    function clearResult() { setDuplicate(null); setCompleted(null); setConfirmation(null); setError(""); }
    async function execute(input: RecommendationInput, confirmed: boolean, approval?: CreditApproval) {
        // React의 상태 반영 전 연속 클릭도 막는다. 실제 차감·인증 검증은 서버가 매번 수행한다.
        if (busyRef.current || !allowed) return;
        busyRef.current = true; setBusy(true); setError(""); setCompleted(null); setDuplicate(null); setConfirmation(null);
        const owner = auth.member?.memberNo;
        const valid = guard();
        try {
            if (confirmed) {
                const result = await requestNewRecommendation(input, approval);
                if (valid()) setCompleted({ owner, result });
            } else {
                const decision = await prepareRecommendation(input, !free && !!account.data?.credits);
                if (valid()) {
                    if (decision.type === "duplicate") setDuplicate({ ...decision, owner });
                    else if (decision.type === "approval" && account.data?.credits)
                        setConfirmation({ input, credits: account.data.credits });
                    else if (decision.type === "completed") setCompleted({ owner, result: decision.result });
                }
            }
        } catch (error) {
            if (valid()) {
                const changed = changedCreditApproval(error);
                if (changed) {
                    queryClient.setQueryData<Account>(["account", owner], previous =>
                        previous ? { ...previous, balance: changed.credits.balance, credits: changed.credits } : previous);
                    setConfirmation({ input, credits: changed.credits, message: changed.message });
                } else setError(errorMessage(error));
            }
        }
        finally {
            if (valid()) {
                busyRef.current = false; setBusy(false);
                void queryClient.invalidateQueries({ queryKey: ["account", owner] });
                void queryClient.invalidateQueries({ queryKey: ["history", owner] });
            }
        }
    }
    function submit(event: React.FormEvent<HTMLFormElement>) {
        event.preventDefault();
        confirmationTrigger.current = submitButton.current;
        if (mode === "SAKE" && food.trim()) void execute({ kind: "SAKE", food: food.trim() }, false);
        else if (mode === "FOOD" && current) void execute({ kind: "FOOD", sakeNo: current.no }, false);
    }
    return <><Header /><main id="main-content" className="page-shell space-y-6 py-8 sm:py-12">
        <h1 className="text-3xl font-semibold tracking-tight">사케 페어링</h1>
        <aside className="ui-panel p-5 text-sm leading-7" aria-label="추천 이용 상태">
            {auth.status === "loading" || (auth.status === "authenticated" && account.isPending) ? <p role="status">이용 가능 여부를 확인하는 중…</p> :
                account.isError && auth.status === "authenticated" ? <p role="alert">회원 정보를 확인하지 못했습니다. {errorMessage(account.error)}</p> :
                free && allowed ? <p className="font-semibold">{account.data?.demo ? "무료 체험 계정" : "크레딧 차감 없이 추천을 이용할 수 있습니다."}</p> : account.data?.credits && (allowed || account.data.credits.grantPending) ? <CreditBalances credits={account.data.credits} /> : allowed ? <><p className="font-semibold">잔여 크레딧 {account.data?.balance}개</p>{account.data?.balance === 0 && <p>크레딧이 부족합니다. 이전 추천은 무료로 볼 수 있습니다.</p>}</> :
                    auth.status === "anonymous" ? <p>추천을 받으려면 <Link href={loginHref} className="underline underline-offset-4">로그인</Link>해 주세요.</p> :
                    <p>이 계정은 아직 추천을 이용할 수 없습니다.</p>}
            <div className="mt-3 flex flex-wrap gap-x-5 gap-y-2"><Link className="underline underline-offset-4" href="/examples">추천 예시</Link><Link className="underline underline-offset-4" href="/account">마이페이지</Link></div>
        </aside>
        <section className="ui-panel p-5 sm:p-7" aria-label="추천 조건">
            <div className="mb-5 flex flex-wrap gap-2" aria-label="추천 방향">
                {([["SAKE", "음식으로 사케 찾기"], ["FOOD", "사케로 음식 찾기"]] as const).map(([value,label]) => <button key={value} type="button" disabled={busy} aria-pressed={mode === value} onClick={() => { clearResult(); setMode(value); }}
                    className={mode === value ? "ui-button" : "ui-button-secondary"}>{label}</button>)}
            </div>
            <form onSubmit={submit} className="space-y-5">
                {mode === "SAKE" ? <label className="flex flex-col gap-2 text-sm font-medium">음식<input aria-label="음식" aria-describedby="food-notice" className="ui-input" value={food} maxLength={200} disabled={busy} placeholder="예: 삼겹살, 스키야키, 회"
                    onChange={e => { clearResult(); setFood(e.target.value); }} required /><span id="food-notice" className="text-sm font-normal text-stone-600">음식 문구가 AI로 전송될 수 있습니다. 이름이나 연락처는 입력하지 마세요.</span></label> :
                    <div className="space-y-3"><label className="flex flex-col gap-2 text-sm font-medium">사케 이름<input className="ui-input" value={selected ? selected.nameKo || selected.nameJa : validNo ? initialSake?.nameKo || initialSake?.nameJa || "" : search}
                        onChange={e => { clearResult(); setSelected(null); setSearch(e.target.value); }} disabled={busy || validNo} placeholder="두 글자 이상 입력해 주세요" /></label>
                        {validNo && initial.isPending && <p role="status" className="text-sm">선택한 제품을 확인하고 있습니다…</p>}
                        {initial.isError && validNo && <p role="alert" className="text-sm text-red-700">{errorMessage(initial.error)}</p>}
                        {searchQuery.isFetching && <p role="status" className="text-sm">사케를 찾고 있습니다…</p>}
                        {searchQuery.isError && <p role="alert" className="text-sm text-red-700">사케 검색에 실패했습니다. 잠시 후 다시 입력해 주세요.</p>}
                        {!selected && !validNo && search.trim().length >= 2 && searchQuery.data && <ul className="max-h-64 overflow-auto rounded-md border border-stone-200">
                            {searchQuery.data.map(item => <li key={item.no}><button type="button" disabled={busy} className="w-full min-h-11 px-4 py-3 text-left text-sm hover:bg-stone-50 focus-visible:outline-2 focus-visible:outline-stone-700" onClick={() => { clearResult(); setSelected(item); }}>{item.nameKo || item.nameJa}</button></li>)}
                            {!searchQuery.data.length && <li className="p-4 text-sm text-stone-500">검색 결과가 없습니다.</li>}</ul>}
                        {current && <div className="flex gap-4 rounded-md bg-stone-50 p-4"><div className="relative h-24 w-16 shrink-0"><SakeImage src={current.imageUrl} alt={current.nameKo || current.nameJa} /></div><div className="min-w-0 flex-1 space-y-3"><p className="break-words text-sm text-stone-600">선택한 제품: <Link className="underline" href={`/sake/${current.no}`}>{current.nameKo || current.nameJa}</Link></p>
                            {selectedDetail.data && <ProductFacts product={selectedDetail.data} />}</div></div>}
                    </div>}
                <button ref={submitButton} className="ui-button" disabled={!allowed || busy || (mode === "SAKE" ? !food.trim() : !current)}>{busy ? "추천받는 중…" : "추천받기"}</button>
                {allowed && !free && <p className="text-sm text-stone-600">새 추천은 1크레딧이 필요합니다.</p>}
            </form>
        </section>
        {busy && <p role="status" className="ui-state">추천을 불러오는 중…</p>}
        {error && <div ref={failure} tabIndex={-1} role="alert" className="rounded-lg border border-red-200 bg-red-50 p-5 text-sm leading-7 text-red-800"><p>{error}</p><p className="mt-2">이전 기록을 확인하지 못하면 크레딧을 차감하지 않습니다. 응답이 끊겼다면 같은 조건으로 다시 확인해 주세요.</p></div>}
        {currentDuplicate && <section ref={notice} tabIndex={-1} role="region" aria-labelledby="duplicate-title" className="rounded-lg border border-amber-300 bg-amber-50 p-6 focus-visible:outline-2 focus-visible:outline-stone-700">
            <h2 id="duplicate-title" className="text-lg font-semibold">같은 조건의 추천 기록이 있습니다</h2>
            <p className="mt-3 text-sm leading-7 text-stone-600">추천일 {new Date(currentDuplicate.previous.completedAtEpoch * 1000).toLocaleString("ko-KR")} · 열람 만료 {new Date(currentDuplicate.previous.expiresAtEpoch * 1000).toLocaleString("ko-KR")}</p>
            <p className="mt-2 text-sm leading-7">새로 추천받아도 이전과 같은 결과가 나올 수 있습니다.</p>
            <div className="mt-5 flex flex-wrap gap-3"><Link className="ui-button" href={`/account/recommendations/${currentDuplicate.previous.id}`}>이전 결과 보기 (무료)</Link>
                <button type="button" className="ui-button-secondary" disabled={busy || (!free && !(account.data?.credits?.availableBalance ?? account.data?.balance))} onClick={event => {
                        confirmationTrigger.current = event.currentTarget;
                        if (!free && account.data?.credits) setConfirmation({ input: currentDuplicate.condition, credits: account.data.credits });
                        else void execute(currentDuplicate.condition, true);
                    }}>{free ? "새로 추천받기 (무료)" : "새로 추천받기 (1크레딧)"}</button>
                <button type="button" className="min-h-11 px-3 text-sm underline" onClick={() => setDuplicate(null)}>취소</button></div>
            {!free && !(account.data?.credits?.availableBalance ?? account.data?.balance) && <p className="mt-3 text-sm">크레딧이 부족합니다.</p>}
        </section>}
        {confirmation && <CreditApprovalDialog credits={confirmation.credits} message={confirmation.message} restoreFocus={restoreFocus}
            close={() => setConfirmation(null)} confirm={approval => void execute(confirmation.input, true, approval)} />}
        {result && <PairingResult result={snapshotView(result)} />}
    </main></>;
}
