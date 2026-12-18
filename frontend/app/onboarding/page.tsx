"use client";

import { useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import Link from "next/link";
import Header from "@/components/layout/Header";
import VerificationStep from "@/components/onboarding/VerificationStep";
import { ExampleResult } from "@/components/recommend/ExampleBrowser";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import { errorMessage } from "@/app/api/auth";
import { getExamples } from "@/app/api/examples";
import {
    confirmExperience, getOnboarding, purposes, savePreferences, saveProfile, startExperience, tastes, type Onboarding,
} from "@/app/api/onboarding";

type Step = "PROFILE" | "PREFERENCES" | "EXPERIENCE" | "VERIFICATION_PENDING";
const titles: Record<Step, string> = {
    PROFILE: "표시 이름", PREFERENCES: "취향과 이용 목적", EXPERIENCE: "추천 예시 체험", VERIFICATION_PENDING: "최종 검증 대기",
};

export default function OnboardingPage() {
    const { status, member, generation } = useAuth();
    const router = useRouter();
    useEffect(() => {
        if (status === "anonymous") router.replace("/login?returnTo=%2Fonboarding");
    }, [router, status]);

    return <><Header /><main id="main-content" className="page-shell max-w-4xl py-8 sm:py-12">
        <h1 className="break-keep text-3xl font-semibold">프로필과 취향 설정</h1>
        {status === "authenticated" && member ? <OnboardingForm key={generation} memberNo={member.memberNo} /> :
            <p role="status" className="ui-state mt-5">로그인 상태를 확인하고 있습니다.</p>}
        <nav aria-label="다른 페이지" className="mt-6 flex flex-wrap gap-3">
            <Link className="ui-button-secondary" href="/account">마이페이지</Link>
            <Link className="ui-button-secondary" href="/sake">사케 둘러보기</Link>
        </nav>
    </main></>;
}

function OnboardingForm({ memberNo }: { memberNo: number }) {
    const guard = useSessionGuard();
    const cache = useQueryClient();
    const queryKey = ["onboarding", memberNo];
    const query = useQuery({ queryKey, queryFn: getOnboarding, retry: false, refetchOnWindowFocus: false });
    const [editing, setEditing] = useState<Step | null>(null);
    const [name, setName] = useState<string | null>(null);
    const [taste, setTaste] = useState<keyof typeof tastes | null>(null);
    const [purpose, setPurpose] = useState<keyof typeof purposes | null>(null);
    const [personal, setPersonal] = useState<boolean | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const pending = useRef(false);
    const heading = useRef<HTMLHeadingElement>(null);
    const state = query.data;
    const optional = state?.stage === "OPTIONAL";
    const resumeStep = state?.stage === "OPTIONAL" ? "PROFILE" :
        state?.experienceRefreshRequired ? "EXPERIENCE" :
        state?.stage === "COMPLETE" ? "PROFILE" : state?.stage;
    const step = editing ?? resumeStep;

    useEffect(() => { heading.current?.focus(); }, [step]);
    const choices = useQuery({
        queryKey: ["public-pairing-examples"], queryFn: getExamples, enabled: step === "EXPERIENCE", retry: false,
    });

    async function save(operation: () => Promise<Onboarding>, next?: Step | null, clear?: () => void) {
        if (pending.current) return;
        pending.current = true;
        setBusy(true);
        setError("");
        setNotice("");
        const valid = guard();
        try {
            const updated = await operation();
            if (!valid()) return;
            cache.setQueryData(queryKey, updated);
            clear?.();
            if (next !== undefined) setEditing(next);
            setNotice("저장했습니다.");
        } catch (failure) {
            if (valid()) setError(errorMessage(failure));
        } finally {
            pending.current = false;
            if (valid()) setBusy(false);
        }
    }

    if (!state || !step || !resumeStep) return <div className="ui-state mt-5">
        {query.isError ? <><p role="alert">{errorMessage(query.error)}</p>
            <button type="button" className="ui-button-secondary mt-3" onClick={() => query.refetch()}>다시 불러오기</button></> :
            <p role="status">저장한 진행을 확인하고 있습니다.</p>}
    </div>;
    if (state.stage === "COMPLETE" && state.displayName && !editing) return <section className="ui-panel mt-5 space-y-4 p-4 sm:p-8">
        <h2 className="text-2xl font-semibold">온보딩 완료</h2>
        <p role="status">마이페이지에서 최초 혜택 적용 여부와 크레딧 잔액을 확인할 수 있습니다.</p>
        <div className="flex flex-wrap gap-3">
            <button className="ui-button-secondary" onClick={() => setEditing("PROFILE")}>프로필 수정</button>
            <button className="ui-button-secondary" onClick={() => setEditing("PREFERENCES")}>취향 수정</button>
        </div>
    </section>;
    const displayName = name ?? state.displayName ?? state.suggestedName ?? "";
    const selectedTaste = taste ?? state.taste;
    const selectedPurpose = purpose ?? state.purpose;
    const applies = personal ?? state.personalization;
    const chooseStep = (next: Step) => { setEditing(next); setError(""); setNotice(""); };

    return <section className="ui-panel mt-5 space-y-6 p-4 sm:p-8" aria-labelledby="onboarding-step">
        {!optional && <ol aria-label="진행 단계" className="flex flex-wrap gap-x-4 gap-y-2 text-sm text-stone-600">
            {Object.entries(titles).map(([key, label]) => <li key={key} aria-current={key === step ? "step" : undefined}
                className={key === step ? "font-semibold text-stone-900" : undefined}>{label}</li>)}
        </ol>}
        <h2 id="onboarding-step" ref={heading} tabIndex={-1} className="break-keep text-2xl font-semibold">{titles[step]}</h2>
        {step === "PROFILE" && <form className="space-y-4" onSubmit={event => {
            event.preventDefault();
            void save(() => saveProfile(state.version, displayName), optional ? "PREFERENCES" : null, () => setName(null));
        }}>
            <label className="block text-sm" htmlFor="display-name">표시 이름</label>
            <input id="display-name" value={displayName} required maxLength={64} autoComplete="nickname"
                className="ui-input w-full" aria-describedby="display-name-note"
                onChange={event => setName(event.target.value)} />
            <p id="display-name-note" className="text-sm text-stone-600">마이페이지에 표시됩니다. 최대 32자까지 입력할 수 있습니다.</p>
            <div className="flex flex-wrap gap-3">
                <button disabled={busy || !displayName.trim()} className="ui-button">{optional ? "저장하고 다음" : "저장하고 계속"}</button>
                {(optional || state.stage === "COMPLETE") && <button type="button" disabled={busy}
                    className="ui-button-secondary" onClick={() => chooseStep("PREFERENCES")}>취향 수정</button>}
            </div>
            {state.stage !== "PROFILE" && !optional && <button type="button" disabled={busy}
                className="ui-button-secondary ml-2" onClick={() => chooseStep(resumeStep)}>진행 화면으로</button>}
        </form>}
        {step === "PREFERENCES" && <form className="space-y-5" onSubmit={event => {
            event.preventDefault();
            if (selectedTaste && selectedPurpose) {
                void save(() => savePreferences(state.version, selectedTaste, selectedPurpose, applies),
                    optional || state.stage === "COMPLETE" ? "PREFERENCES" : null, () => {
                    setTaste(null);
                    setPurpose(null);
                    setPersonal(null);
                });
            }
        }}>
            <label className="block space-y-2 text-sm">좋아하는 맛
                <select className="ui-input block w-full" value={selectedTaste ?? ""} required
                    onChange={event => setTaste(event.target.value as keyof typeof tastes)}>
                    <option value="" disabled>선택해 주세요</option>
                    {Object.entries(tastes).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                </select>
            </label>
            <label className="block space-y-2 text-sm">주로 이용하려는 목적
                <select className="ui-input block w-full" value={selectedPurpose ?? ""} required
                    onChange={event => setPurpose(event.target.value as keyof typeof purposes)}>
                    <option value="" disabled>선택해 주세요</option>
                    {Object.entries(purposes).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                </select>
            </label>
            <label className="flex min-h-11 items-center gap-2 text-sm">
                <input type="checkbox" checked={applies} onChange={event => setPersonal(event.target.checked)} />
                개인화 추천에 이 취향 사용
            </label>
            <p className="break-keep text-sm text-stone-600">개인화가 지원되는 경우, 음식과 어울리는 사케의 추천 순서에 취향을 반영할 수 있습니다.</p>
            <div className="flex flex-wrap gap-3">
                <button type="button" disabled={busy} className="ui-button-secondary" onClick={() => chooseStep("PROFILE")}>이전</button>
                <button className="ui-button" disabled={busy || !selectedTaste || !selectedPurpose}>{optional || state.stage === "COMPLETE" ? "저장" : "저장하고 계속"}</button>
            </div>
        </form>}
        {step === "EXPERIENCE" && <div className="space-y-5">
            {state.experienceRefreshRequired && <p role="status">추천 예시가 변경되었습니다. 새 예시를 확인해 주세요.</p>}
            <p className="break-keep text-sm text-stone-700">두 방향 중 하나를 선택하세요. 체험용 예시에는 크레딧이 들지 않습니다.</p>
            {choices.isPending ? <p role="status">예시를 불러오는 중입니다.</p> : choices.isError ?
                <button className="ui-button-secondary" onClick={() => choices.refetch()}>예시 다시 불러오기</button> :
                <div className="flex flex-wrap gap-2" aria-label="추천 방향 선택">
                    {(["SAKE", "FOOD"] as const).map(kind => {
                        const example = choices.data?.find(candidate => candidate.kind === kind);
                        return example && <button key={kind} className="ui-button-secondary" disabled={busy}
                            aria-pressed={state.experience?.example.kind === kind}
                            onClick={() => void save(() => startExperience(state.version, example.slug))}>
                            {kind === "SAKE" ? "음식 → 사케" : "사케 → 음식"}
                        </button>;
                    })}
                </div>}
            {state.experience && <>
                <p className="break-keep font-medium">{state.experience.example.title}</p>
                <ExampleResult example={state.experience.example} />
                <button className="ui-button" disabled={busy} onClick={() => {
                    const experience = state.experience;
                    if (experience) void save(() => confirmExperience(state.version, experience), null);
                }}>예시를 확인하고 계속</button>
            </>}
            <button className="ui-button-secondary" disabled={busy} onClick={() => chooseStep("PREFERENCES")}>이전</button>
        </div>}
        {step === "VERIFICATION_PENDING" && <div className="space-y-4">
            <p className="break-keep">프로필, 취향과 추천 예시 체험을 저장했습니다.</p>
            <p className="text-sm text-stone-600">현재 잔액은 0크레딧입니다. Cloudflare Turnstile 보안 검증 후 온보딩을 완료하세요. 최초 무료 크레딧은 지급일부터 14일간 한국 시간 기준 하루 최대 3회 사용할 수 있습니다.</p>
            <VerificationStep key={state.version} memberNo={memberNo} version={state.version} />
            <button className="ui-button-secondary" onClick={() => chooseStep("PREFERENCES")}>취향 수정</button>
        </div>}
        {error && <div className="space-y-3"><p role="alert" className="break-keep text-sm text-red-700">{error}</p>
            <button className="ui-button-secondary" onClick={() => query.refetch()}>최신 진행 불러오기</button></div>}
        {notice && <p role="status" className="text-sm text-stone-700">{notice}</p>}
    </section>;
}
