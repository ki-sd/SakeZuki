"use client";

import { isAxiosError } from "axios";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { acceptOnboardingCompletion, captureSession, errorMessage } from "@/app/api/auth";
import {
    completeOnboarding, getOnboarding, getVerification, getVerificationPolicy, issueVerification,
    submitVerification, type VerificationAttempt,
} from "@/app/api/onboarding";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import TurnstileWidget from "./TurnstileWidget";

export default function VerificationStep({ memberNo, version }: { memberNo: number; version: number }) {
    const guard = useSessionGuard();
    const cache = useQueryClient();
    const router = useRouter();
    const queryKey = ["onboarding-verification", memberNo, version];
    const policy = useQuery({ queryKey: ["onboarding-verification-policy", memberNo], queryFn: getVerificationPolicy, retry: false });
    const current = useQuery({
        queryKey, queryFn: () => getVerification(version),
        enabled: policy.data?.enabled === true, retry: false, refetchOnWindowFocus: false,
    });
    const attempt = current.data;
    const [token, setToken] = useState<string | null>(null);
    const [tokenExpired, setTokenExpired] = useState(false);
    const [time, setTime] = useState(0);
    const [busy, setBusy] = useState("");
    const [error, setError] = useState("");
    const [retryUntil, setRetryUntil] = useState(0);
    const pending = useRef(false);
    const expired = useCallback(() => { setToken(null); setTokenExpired(true); }, []);
    const deadline = attempt?.expiresAt ?? 0;
    const retryAt = attempt?.state === "PROCESSING" ? attempt.retryAt ?? 0 : 0;

    useEffect(() => {
        const next = [deadline, retryAt, retryUntil].filter(value => value > time);
        if (!next.length) return;
        const target = Math.min(...next);
        const timer = window.setTimeout(() => setTime(target), Math.max(0, target * 1000 - Date.now()));
        return () => window.clearTimeout(timer);
    }, [deadline, retryAt, retryUntil, time]);

    function store(updated: VerificationAttempt | null) {
        cache.setQueryData(queryKey, updated);
        if (updated?.state !== "PROCESSING") setToken(null);
        setTokenExpired(false);
    }

    async function run(label: string, operation: (valid: () => boolean) => Promise<void>) {
        if (pending.current) return;
        pending.current = true;
        const valid = guard();
        setBusy(label);
        setError("");
        try {
            await operation(valid);
        } catch (failure) {
            if (!valid()) return;
            const limited = isAxiosError(failure) && failure.response?.status === 429;
            const retry = limited ? Number(failure.response?.headers["retry-after"] ?? 5) : 0;
            if (limited && Number.isFinite(retry) && retry > 0)
                setRetryUntil(Math.ceil(Date.now() / 1000) + retry);
            setError(limited ? "요청이 많습니다. 잠시 후 다시 시도해 주세요." : errorMessage(failure));
        } finally {
            pending.current = false;
            if (valid()) setBusy("");
        }
    }

    async function checkProgress(valid: () => boolean) {
        const session = captureSession();
        const progress = await getOnboarding();
        if (!valid()) return false;
        cache.setQueryData(["onboarding", memberNo], progress);
        if (progress.stage !== "COMPLETE") return false;
        acceptOnboardingCompletion(session);
        void cache.invalidateQueries({ queryKey: ["account", memberNo] });
        router.replace("/account");
        return true;
    }

    const disabled = !!busy || retryUntil > time;
    const view = attempt && time >= attempt.expiresAt ? "EXPIRED" : attempt?.state;
    const readyToRecover = attempt?.retryAt == null || time >= attempt.retryAt;
    const submitting = token !== null && (view === "ISSUED" || view === "PROCESSING" && readyToRecover && attempt?.retrySameToken);

    if (policy.isPending) return <p role="status">검증 설정을 확인하고 있습니다.</p>;
    if (policy.isError) return <button className="ui-button-secondary" onClick={() => void policy.refetch()}>검증 설정 다시 불러오기</button>;
    if (!policy.data.enabled || !policy.data.siteKey || !policy.data.action)
        return <p role="status" className="break-keep">진행을 저장했습니다. 최종 검증을 이용할 수 있을 때 이어서 진행해 주세요.</p>;

    return <div className="space-y-4">
        {current.isPending && <p role="status">저장한 검증 상태를 확인하고 있습니다.</p>}
        {current.isError && <button className="ui-button-secondary" disabled={disabled}
            onClick={() => void run("진행을 확인하고 있습니다.", async valid => {
                if (await checkProgress(valid) || !valid()) return;
                const latest = await getVerification(version);
                if (valid()) store(latest);
            })}>최신 진행 불러오기</button>}
        {!current.isPending && !current.isError && !attempt &&
            <button className="ui-button" disabled={disabled} onClick={() => void run("검증을 준비하고 있습니다.", async valid => {
                const next = await issueVerification(version);
                if (valid()) store(next);
            })}>보안 검증 시작</button>}
        {view === "ISSUED" && !tokenExpired && attempt &&
            <TurnstileWidget key={attempt.id} siteKey={policy.data.siteKey} action={policy.data.action}
                attemptId={attempt.id} onToken={setToken} onExpired={expired} />}
        {view === "PROCESSING" && <div className="space-y-3">
            <p role="status" className="break-keep">{readyToRecover ? "검증 결과를 확인해 주세요." : "서버가 보안 검증을 확인하고 있습니다."}</p>
            <button className="ui-button-secondary" disabled={disabled} onClick={() => void run("검증 상태를 확인하고 있습니다.", async valid => {
                const latest = await getVerification(version);
                if (valid()) store(latest);
            })}>검증 상태 확인</button>
        </div>}
        {attempt && submitting && <button className="ui-button" disabled={disabled}
            onClick={() => void run("서버에서 보안 검증을 확인하고 있습니다.", async valid => {
                try {
                    const next = await submitVerification(version, attempt.id, token);
                    if (valid()) store(next);
                } catch (failure) {
                    const status = isAxiosError(failure) ? failure.response?.status : undefined;
                    if (status === 409 && valid()) expired();
                    if (!status || status === 503) {
                        const latest = await getVerification(version).catch(() => null);
                        if (valid() && latest && latest.state !== "ISSUED") {
                            store(latest);
                            if (latest.state === "VERIFIED") return;
                        }
                    }
                    throw failure;
                }
            })}>{view === "PROCESSING" ? "검증 제출 다시 시도" : "검증 제출"}</button>}
        {(view === "REJECTED" || view === "EXPIRED" || tokenExpired || (view === "PROCESSING" && readyToRecover && (!token || !attempt?.retrySameToken))) &&
            <div className="space-y-3">
                {view !== "PROCESSING" && <p role="status" className="break-keep">
                    {view === "REJECTED" ? "보안 검증을 확인하지 못했습니다." : "보안 검증 시간이 지났습니다."}
                </p>}
                <button className="ui-button-secondary" disabled={disabled} onClick={() => void run("새 검증을 준비하고 있습니다.", async valid => {
                    if (await checkProgress(valid) || !valid()) return;
                    const next = await issueVerification(version, true);
                    if (valid()) store(next);
                })}>새 보안 검증 시작</button>
            </div>}
        {view === "VERIFIED" && attempt && <div className="space-y-3">
            <p role="status" className="break-keep">{policy.data.grantEnabled ? "보안 검증을 완료했습니다. 최초 무료 크레딧은 지급 조건을 충족하면 받을 수 있습니다." : "보안 검증을 완료했습니다. 현재 최초 지급을 이용할 수 없습니다."}</p>
            {policy.data.grantEnabled && <button className="ui-button" disabled={disabled}
                onClick={() => void run("온보딩 완료 상태를 확인하고 있습니다.", async valid => {
                    if (await checkProgress(valid) || !valid()) return;
                    try {
                        await completeOnboarding(version, attempt.id);
                    } catch (failure) {
                        if (valid() && await checkProgress(valid).catch(() => false)) return;
                        throw failure;
                    }
                    if (valid() && !await checkProgress(valid)) throw new Error("Completion is pending");
                })}>온보딩 완료</button>}
        </div>}
        {busy && <p role="status">{busy}</p>}
        {error && <p role="alert" className="break-keep text-sm text-red-700">{error}</p>}
    </div>;
}
