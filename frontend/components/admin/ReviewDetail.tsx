"use client";

import Link from "next/link";
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
    accessDenied, readDuplicates, readJob, readReview, reviewError, statusCode, writeReview,
    type ApprovalJob, type Duplicates, type ReviewDetail as Detail, type ReviewWrite,
} from "@/app/api/admin-review";
import {readReviewImage} from "@/app/api/ugc-review";
import ReviewImageEditor,{SelectedReviewImage} from "./ReviewImageEditor";
import ReviewLicenseStatus from "./ReviewLicenseStatus";
import ImageRightsPanel from "./ImageRightsPanel";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import SubmissionForm from "@/components/submissions/SubmissionForm";
import { submissionDate } from "@/commons/submission-date";
import { useAdminDenied } from "./AdminBoundary";
import { relationName } from "./ReviewList";
import RevisionReview from "./RevisionReview";
import { displayValue, failureLabels, jobInterval, jobLabels, reviewActions, reviewLabels, rightsUtc, keyedWrite, sameReview } from "./review-state";

type ApprovalImage = {asset:string;source:string;until:string|null;independent:boolean};
type Confirmation = { title: string; image?:ApprovalImage; write: ReviewWrite; reason?: string; rights?: { evidence: string; validFrom: string; validUntil: string | null } };
type Mode = "edit" | "revision" | "reject" | "approve" | "image" | null;

function DuplicatePanel({ result }: { result: Duplicates }) {
    return <div className="space-y-3 text-sm">
        <p>제보의 용량 {displayValue(result.submittedCapacityMl)} · 상품 변형 {displayValue(result.submittedVariant)}.
            {result.unavailableCatalogFields.length > 0 && " 기존 카탈로그에는 이 비교 항목이 없습니다."}</p>
        {result.sourcesTruncated && <p>후보의 출처 식별자 일부만 표시합니다.</p>}
        {!result.candidates.length && <p>이름으로 찾은 후보가 없습니다. 같은 상품이 이미 등록되어 있는지 확인해 주세요.</p>}
        {!!result.candidates.length && <ul className="divide-y divide-stone-200" aria-label="중복 후보">
            {result.candidates.map(({ catalog, matchReasons, reviewDifferences, sourceIdentifiers }) => <li key={catalog.no} className="min-w-0 space-y-1 py-3 break-words [overflow-wrap:anywhere]">
                <Link className="font-semibold underline" href={`/sake/${catalog.no}`} target="_blank" rel="noopener noreferrer">
                    {[catalog.ko, catalog.ja].filter(Boolean).join(" · ")} (새 탭)
                </Link>
                <p>가나 {displayValue(catalog.kana)} · 특정명칭 {displayValue(catalog.designation)}</p>
                <p>양조장 {[catalog.brewery.ko, catalog.brewery.ja].filter(Boolean).join(" · ") || "—"}
                    {" · "}브랜드 {[catalog.brand.ko, catalog.brand.ja].filter(Boolean).join(" · ") || "—"}</p>
                <p>일치 {matchReasons.join(", ") || "없음"} · 차이 {reviewDifferences.join(", ") || "없음"}</p>
                {!!sourceIdentifiers.length && <p>출처 {sourceIdentifiers.map(item => item.system + ":" + item.externalKey).join(", ")}</p>}
            </li>)}
        </ul>}
    </div>;
}

function JobPanel({ job, status, blocked, open }: { job: ApprovalJob; status: Detail["submission"]["status"]; blocked: boolean; open: (confirmation: Confirmation) => void }) {
    const actions = reviewActions(status, false, job.state, job.requestedByCurrentAdmin);
    return <div className="space-y-3 text-sm">
        <p className="font-semibold">{jobLabels[job.state]} · 작업 #{job.id} · 리비전 {job.revisionNo} · {job.attempts}회 시도</p>
        {!!job.failureCode && <p>{failureLabels[job.failureCode] ?? "작업 정보를 확인하고 재검수해 주세요."} <code className="break-all">{job.failureCode}</code></p>}
        {job.lastAttemptAt && <p>마지막 시도 {submissionDate(job.lastAttemptAt)}</p>}
        {job.nextAttemptAt && <p>다음 처리 예정 {submissionDate(job.nextAttemptAt)}</p>}
        {job.leaseUntil && <p>작업 잠금 만료 {submissionDate(job.leaseUntil)}</p>}
        <p>현재 권리 유효 {job.currentGrant ? "예" : "아니요"} · 공개 이미지 참조 {job.activePublicReference ? "있음" : "없음"}</p>
        {job.state === "RETRYABLE_FAILURE" && !job.requestedByCurrentAdmin && <p>원래 승인 요청 관리자만 즉시 재시도할 수 있습니다.</p>}
        <div className="flex flex-wrap gap-2">
            {actions.retry && <button className="ui-button-secondary" type="button" disabled={blocked} onClick={() => open({ title: "승격 작업 재시도",
                write: { path: `/approval-job/${job.id}/retry` } })}>승격 작업 재시도</button>}
            {actions.cancel && <button className="ui-button-secondary border-red-300 text-red-800" type="button" disabled={blocked} onClick={() => open({ title: "승격 작업 중단",
                write: { path: `/approval-job/${job.id}/cancel` } })}>승격 작업 중단</button>}
        </div>
    </div>;
}

function ActionForm({ mode, detail, reviewed, open, approvalImage }: { mode: Exclude<Mode, "edit" | null>; detail: Detail;
    reviewed: boolean; open: (confirmation: Confirmation) => void; approvalImage:ApprovalImage|null }) {
    const [error, setError] = useState("");
    const image = mode === "image";
    const approval = mode === "image" || mode === "approve";
    const names = { revision: "보완 요청", reject: "제보 반려", approve: "이미지 없이 승인", image: "이미지 포함 승인" };
    function prepare(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        const values = new FormData(event.currentTarget);
        const reason = String(values.get("reason") ?? "").trim();
        if (!reason) { setError("처리 사유를 입력해 주세요."); return; }
        const { submission, current } = detail;
        const base = { expectedVersion: submission.version, revisionNo: current.number, reason };
        const identityConfirmed = values.get("identity") === "on";
        if (approval && (!reviewed || !identityConfirmed)) {
            setError("현재 수정본을 기준으로 중복 후보와 같은 상품인지 확인해 주세요.");
            return;
        }
        let rights: Confirmation["rights"];
        if (image) {
            const validFrom = rightsUtc(String(values.get("from") ?? ""));
            const until = String(values.get("until") ?? "");
            const validUntil = until ? rightsUtc(until) : null;
            if (!validFrom || (until && !validUntil) || Date.parse(validFrom) > Date.now()
                || (validUntil && (Date.parse(validUntil) <= Date.now() || validUntil <= validFrom))) {
                setError("권리가 현재 유효하도록 UTC 시작과 종료 시각을 확인해 주세요.");
                return;
            }
            const basis = String(values.get("evidence") ?? "").trim();
            const source = String(values.get("source") ?? "").trim();
            const evidence = approvalImage?.independent ? `출처 ${source} / 권리 근거 ${basis}` : basis;
            if (!basis || (approvalImage?.independent && !source) || evidence.length > 500
                || values.get("grant") !== "on" || !approvalImage) {
                setError("현재 첨부와 공개 권리 근거를 명시적으로 확인해 주세요.");
                return;
            }
            rights = { evidence, validFrom, validUntil };
        }
        const path = image ? "/image-approvals" : approval ? "/approvals" : "/decisions";
        const body = approval ? {
            ...base, identityConfirmed,
            ...(rights ? { attachmentId: approvalImage?.asset, rights: { ...rights, decision: "GRANTED", scope: "PUBLIC_WEB" } } : {}),
        } : { ...base, decision: mode === "revision" ? "REQUEST_REVISION" : "REJECT" };
        setError("");
        open({ title: names[mode], reason, rights, image: image ? approvalImage ?? undefined : undefined, write: keyedWrite(path, body) });
    }
    return <form onSubmit={prepare} className="space-y-4">
        <h3 className="font-semibold">{names[mode]}</h3>
        <label className="grid gap-1 text-sm">처리 사유
            <input className="ui-input w-full" name="reason" required maxLength={500} />
        </label>
        {approval && <label className="flex items-start gap-2 text-sm">
            <input type="checkbox" name="identity" required disabled={!reviewed} /> 중복 후보와 상품 동일성을 검토했습니다.
        </label>}
        {image && <fieldset className="min-w-0 space-y-3 rounded border border-stone-200 p-3">
            <legend className="font-medium">관리자 권리 판단</legend>
            <label className="flex items-start gap-2 text-sm"><input name="grant" type="checkbox" required /> 공개 웹 이용 권리를 확보했습니다.</label>
            {approvalImage?.independent && <label className="grid gap-1 text-sm">교체 이미지 출처
                <input name="source" className="ui-input w-full" required maxLength={180} />
            </label>}
            <label className="grid gap-1 text-sm">권리 근거
                <input name="evidence" className="ui-input w-full" required maxLength={approvalImage?.independent ? 300 : 500} />
            </label>
            <div className="grid min-w-0 gap-3 sm:grid-cols-2">
                <label className="grid min-w-0 gap-1 text-sm">권리 시작 (UTC)
                    <input className="ui-input w-full min-w-0 max-w-full" type="datetime-local" name="from" required />
                </label>
                <label className="grid min-w-0 gap-1 text-sm">권리 종료 (UTC, 선택)
                    <input className="ui-input w-full min-w-0 max-w-full" type="datetime-local" name="until" />
                </label>
            </div>
        </fieldset>}
        {error && <p role="alert" className="text-sm text-red-800">{error}</p>}
        <button className="ui-button-secondary" type="submit">확인 화면 열기</button>
    </form>;
}

function DetailWorkspace({ detail, commit, stored, busy, clear }: {
    detail: Detail; commit: (confirmation: Confirmation) => void; stored: Confirmation | null;
    busy: boolean; clear: () => void;
}) {
    const { submission, current, original, previous, approval } = detail;
    const cache = useQueryClient();
    const deny = useAdminDenied();
    const [mode, setMode] = useState<Mode>(null);
    const [confirmation, setConfirmation] = useState<Confirmation | null>(null);
    const [showDuplicates, setShowDuplicates] = useState(false);
    const [verifiedAsset,setVerifiedAsset]=useState<string|null>(null);
    const [selecting,setSelecting]=useState(false);
    const imageQuery=useQuery({queryKey:["review-image",submission.id,submission.version],queryFn:async ({signal})=>{
        try { return await readReviewImage(submission.id,signal); }
        catch(error){if (!signal.aborted) deny(error);throw error;}
    }});
    const imageReview=imageQuery.data?.version===submission.version && imageQuery.data.revision===current.number ? imageQuery.data : null;
    const extension=imageReview?.enabled===true;
    async function reloadSelection() {
        setShowDuplicates(false);setConfirmation(null);setMode(null);setVerifiedAsset(null);
        await Promise.all([
            cache.invalidateQueries({queryKey:["review",submission.id]},{throwOnError:true}),
            cache.invalidateQueries({queryKey:["review-image",submission.id]},{throwOnError:true}),
        ]);
        const latest = cache.getQueryData<Detail>(["review", submission.id]);
        if (latest && latest.submission.status === "PENDING") {
            await cache.prefetchQuery({queryKey:["duplicates",submission.id,latest.submission.version],
                queryFn:({signal})=>readDuplicates(submission.id,signal)});
        }
    }
    const confirmationTitle = useRef<HTMLHeadingElement>(null);
    const summary = submission.approvalJob;
    useEffect(() => { if (confirmation || stored) confirmationTitle.current?.focus(); }, [confirmation, stored]);
    const duplicates = useQuery({ queryKey: ["duplicates", submission.id, submission.version], enabled: showDuplicates,
        queryFn: async ({ signal }) => {
            try { return await readDuplicates(submission.id, signal); } catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const job = useQuery({
        queryKey: ["job", submission.id, summary?.id],
        enabled: !!summary,
        queryFn: async ({ signal }) => {
            try { return await readJob(submission.id, summary!.id, signal); } catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
        refetchInterval: query => jobInterval(query.state.data?.state ?? summary?.state, query.state.fetchFailureCount),
        refetchIntervalInBackground: false,
    });
    useEffect(() => {
        if (job.data && (job.data.state !== summary?.state || (job.data.state === "COMPLETED" && !approval)))
            void cache.invalidateQueries({ queryKey: ["review", submission.id], exact: true });
    }, [cache, job.data, summary?.state, approval, submission.id]);

    const actions = reviewActions(submission.status, !!summary?.active || !!job.data && jobInterval(job.data.state, 0) !== false);
    const duplicateResult = duplicates.data;
    const reviewed = showDuplicates && !!duplicateResult && !duplicates.isError && duplicateResult.version === submission.version &&
        duplicateResult.currentRevision === current.number;
    const legacyImage = current.attachment?.status === "READY" && !!current.attachment.previewUrl &&
        current.data.imageConsent === true && !!current.data.imageRights ? current.attachment.id : null;
    const selected=imageReview?.selectedAsset ?? null;
    const effectiveImage=selected ?? legacyImage;
    const sourceLicense=selected ? imageReview?.licenses.imageEdit : imageReview?.licenses.image;
    const imageAllowed=!extension || !!imageReview.licenses.information
        && (!!sourceLicense || !!selected && imageReview.independentSelection);
    const approvalImage:ApprovalImage|null=effectiveImage ? {asset:effectiveImage,
        source:selected ? (imageReview?.independentSelection ? "관리자 교체 원천" : "사용자 첨부의 서버 편집본") : "사용자 첨부",
        until:sourceLicense?.expiresAt ?? null, independent:!!selected && !!imageReview?.independentSelection} : null;
    const canImage=!!imageReview && imageAllowed && !!effectiveImage && (!selected || verifiedAsset===selected);
    const canApprove=!!imageReview && (!extension || !selected && !imageReview.userAttachment && !!imageReview.licenses.information);
    const candidate = stored ?? confirmation;
    const isApproval = candidate?.write.path === "/approvals" || candidate?.write.path === "/image-approvals";
    const scopedConfirm = !selecting && !!candidate && (candidate.write.path.startsWith("/approval-job/") ? submission.status === "PENDING"
        && !!job.data && candidate.write.path.startsWith(`/approval-job/${job.data.id}/`)
        && (candidate.write.path.endsWith("/retry") ? job.data.state === "RETRYABLE_FAILURE" && job.data.requestedByCurrentAdmin
            : jobInterval(job.data.state, 0) !== false) : actions.edit && (!isApproval || reviewed && (candidate.image ? canImage && candidate.image.asset===effectiveImage : canApprove)));
    const retrying = !!stored;
    return <>
        <header className="ui-panel min-w-0 space-y-2 p-4 sm:p-6">
            <h1 className="break-words text-2xl font-semibold [overflow-wrap:anywhere]">{submission.nameKo || submission.nameJa}</h1>
            {submission.nameJa && <p className="break-words">{submission.nameJa}</p>}
            <p className="break-all font-mono text-xs">{submission.id}</p>
            <p>{reviewLabels[submission.status]}{summary?.active && " · 승인 진행 중"} · 회원 #{submission.owner} · 버전 {submission.version}</p>
            <p className="text-sm">등록 {submissionDate(submission.createdAt)} · 수정 {submissionDate(submission.updatedAt)}</p>
            <nav aria-label="검수 상세 이동" className="flex flex-wrap gap-x-4 gap-y-2 pt-2 text-sm underline underline-offset-4">
                <Link href="#revision-title">리비전 검토</Link>
                {summary && <Link href="#job-title">승격 작업</Link>}
                {actions.edit && <Link href="#actions">검수 처리</Link>}
                {approval && <Link href="#receipt">승인 영수증</Link>}
            </nav>
        </header>
        {submission.status === "APPROVED" && !approval && <p role="alert" className="ui-state">최종 승인 영수증을 확인할 수 없습니다.</p>}
        {approval && <section className="ui-panel space-y-2 p-4 sm:p-6" aria-labelledby="receipt">
            <h2 id="receipt" className="text-xl font-semibold">승인 영수증</h2>
            <p>리비전 {approval.revisionNo} · 관리자 #{approval.actorNo} · {submissionDate(approval.approvedAt)}</p>
            <p className="whitespace-pre-wrap break-words [overflow-wrap:anywhere]">{approval.reason}</p>
            <p>{approval.includesImage ? "이미지 포함 승인" : "이미지 없는 승인"}</p>
            <Link className="underline" href={`/sake/${approval.sakeNo}`}>공개 상품 #{approval.sakeNo} 보기</Link>
        </section>}
        {summary && <section className="ui-panel space-y-3 p-4 sm:p-6" aria-labelledby="job-title">
            <h2 id="job-title" className="text-xl font-semibold">이미지 승인 작업</h2>
            {job.isPending && <p role="status">작업 정보를 확인하고 있습니다…</p>}
            {job.isError && <p role="alert">{reviewError(job.error)} <button className="underline" onClick={() => void job.refetch()}>다시 조회</button></p>}
            {job.data && <JobPanel job={job.data} status={submission.status} blocked={busy || retrying || job.isError} open={setConfirmation} />}
            {job.data?.state === "COMPLETED" && (!approval || job.data.approval?.sakeNo !== approval.sakeNo ||
                job.data.approval?.currentRevision !== approval.revisionNo) && <p role="status">최종 승인 원장을 다시 확인해 주세요.</p>}
        </section>}
        {imageQuery.isError && <p role="alert" className="ui-panel p-4">이미지 선택과 이용허락을 확인하지 못했습니다.{" "}
            <button className="underline" onClick={()=>void imageQuery.refetch()}>다시 확인</button></p>}
        {extension && actions.edit && <>
            <ReviewLicenseStatus review={imageReview}/>
            {selected && <section className="ui-panel p-4 sm:p-6">
                <SelectedReviewImage key={selected} id={submission.id} asset={selected} onVerified={setVerifiedAsset}/>
            </section>}
            <ReviewImageEditor id={submission.id} review={imageReview} busy={busy || retrying}
                onReload={reloadSelection} onSelect={setSelecting}/>
        </>}
        {extension && imageReview.pendingRightsTarget && <ImageRightsPanel pendingTarget={imageReview.pendingRightsTarget}
            onStopped={async ()=>{await imageQuery.refetch();await job.refetch();}}/>}
        {extension && approval?.includesImage && <ImageRightsPanel initialSakeNo={approval.sakeNo}/>}
        <RevisionReview id={submission.id} current={current}
            history={[original, ...previous].filter(item => item.number !== current.number)} />
        <section className="ui-panel space-y-3 p-4 sm:p-6">
            <h2 className="text-xl font-semibold">상품 동일성 검토</h2>
            <button className="ui-button-secondary" type="button" onClick={() => { setShowDuplicates(true); if (showDuplicates) void duplicates.refetch(); }}>
                {showDuplicates ? "후보 다시 검색" : "중복 후보 확인"}
            </button>
            {showDuplicates && duplicates.isPending && <p role="status">중복 후보를 확인하고 있습니다…</p>}
            {duplicates.isError && <p role="alert">{reviewError(duplicates.error)}</p>}
            {reviewed && <DuplicatePanel result={duplicateResult} />}
        </section>
        {actions.edit && <section className="space-y-4" aria-labelledby="actions">
            <h2 id="actions" className="text-xl font-semibold">검수 처리</h2>
            <div className="flex flex-wrap gap-2">
                {([["edit","관리자 리비전 수정"],["revision","보완 요청"],["reject","반려"],
                    ["approve","이미지 없이 승인"],["image","이미지 포함 승인"]] as const).map(([value, label]) =>
                    <button type="button" key={value} className="ui-button-secondary" aria-pressed={mode === value}
                        disabled={busy || retrying || selecting || (value === "image" && !canImage) || (value === "approve" && !canApprove)} onClick={() => { setConfirmation(null); setMode(mode === value ? null : value); }}>{label}</button>)}
            </div>
            {mode === "edit" && <SubmissionForm initial={{ data: current.data, attachmentId: current.attachment?.id ?? null }}
                admin={{ disabled: busy || retrying }} onSave={async (data, reason) => {
                    if (!reason?.trim()) throw new Error("관리자 수정 사유를 입력해 주세요.");
                    setConfirmation({ title: "관리자 리비전 생성", reason, write: { path: "/revisions",
                        body: JSON.stringify({ expectedVersion: submission.version, reason, data }) } });
                }} />}
            {mode && mode !== "edit" && !retrying && <div className="ui-panel p-4 sm:p-6">
                <ActionForm key={mode} detail={detail} mode={mode} reviewed={reviewed} approvalImage={approvalImage} open={setConfirmation} />
            </div>}
        </section>}
        {candidate && <section className="ui-panel space-y-3 border-amber-400 p-4 sm:p-6" aria-labelledby="confirm-title">
            <h2 tabIndex={-1} ref={confirmationTitle} id="confirm-title" className="text-lg font-semibold">{candidate.title} 확인</h2>
            <p>리비전 {current.number} · 버전 {submission.version}</p>
            <p className="break-words [overflow-wrap:anywhere]">{current.data.sake.ko} · {current.data.sake.ja}
                <br />양조장 {relationName(current.brewery)} · 브랜드 {relationName(current.brand)}</p>
            {candidate.reason && <p className="break-words [overflow-wrap:anywhere]">사유 {candidate.reason}</p>}
            {isApproval && <p>동일성 명시 확인 · {candidate.rights ? "이미지 포함" : "이미지 없이 공개"}</p>}
            {candidate.image && <div className="space-y-1 text-sm">
                <p className="break-all">승인 이미지 {candidate.image.asset} · {candidate.image.source}</p>
                {candidate.image.until && <p>원천 이용허락 만료 {submissionDate(candidate.image.until)}</p>}
            </div>}
            {candidate.rights && <p className="break-words [overflow-wrap:anywhere]">공개 웹 권리 허가 · {candidate.rights.evidence}
                <br />유효기간 (UTC) {candidate.rights.validFrom} ~ {candidate.rights.validUntil ?? "종료 시각 미지정"}</p>}
            {retrying && <p>이전 응답이 확정되지 않았습니다. 처음과 같은 본문과 요청 키로 재확인합니다.</p>}
            <div className="flex flex-wrap gap-2">
                <button type="button" className="ui-button" disabled={busy || !scopedConfirm} onClick={() => {
                    setConfirmation(null);
                    commit(candidate);
                }}>{busy ? "처리 중…" : retrying ? "같은 요청 다시 확인" : "검수 작업 확정"}</button>
                <button type="button" className="ui-button-secondary" disabled={busy} onClick={() => { setConfirmation(null); clear(); }}>{retrying ? "현재 상태 다시 조회" : "확인 닫기"}</button>
            </div>
        </section>}
        <details className="ui-panel space-y-3 p-4 sm:p-6">
            <summary className="cursor-pointer font-semibold">검수 및 수정 이력</summary>
            <ol className="space-y-2 text-sm">{detail.events.map((event, index) => <li key={index} className="break-words [overflow-wrap:anywhere]">
                {submissionDate(event.createdAt)} · {event.role} #{event.actor} · 리비전 {event.revision} · {reviewLabels[event.to as keyof typeof reviewLabels] ?? event.to}
                {event.reason && <p className="whitespace-pre-wrap">{event.reason}</p>}
            </li>)}</ol>
        </details>
    </>;
}

export default function ReviewDetail({ id, returnMember, classification }: { id: string; returnMember?: string; classification?: string }) {
    const deny = useAdminDenied();
    const guard = useSessionGuard();
    const cache = useQueryClient();
    const scope = useRef<AbortController | null>(null);
    const pending = useRef(false);
    const [busy, setBusy] = useState(false);
    const [notice, setNotice] = useState("");
    const [stored, setStored] = useState<{ confirmation: Confirmation; version: number; jobId?: number; jobState?: string } | null>(null);
    const refresh = useCallback(async () => {
        await cache.invalidateQueries({ queryKey: ["review", id] }, { throwOnError: true });
        await cache.invalidateQueries({ queryKey: ["job", id] }, { throwOnError: true });
        await cache.invalidateQueries({queryKey:["review-image",id]}, {throwOnError:true});
    }, [cache, id]);
    useLayoutEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        return () => { controller.abort(); scope.current = null; };
    }, []);
    const detail = useQuery({
        queryKey: ["review", id],
        queryFn: async ({ signal }) => {
            try { return await readReview(id, signal); } catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    async function commit(confirmation: Confirmation) {
        if (!scope.current || !detail.data || pending.current) return;
        const valid = guard();
        const signal = scope.current.signal;
        const version = detail.data.submission.version;
        const jobId = detail.data.submission.approvalJob?.id;
        const jobState = detail.data.submission.approvalJob?.state;
        pending.current = true;
        setBusy(true);
        setNotice("");
        try {
            try {
                await writeReview(id, confirmation.write, signal);
                if (!valid() || signal.aborted) return;
                setStored(null);
                setNotice(confirmation.write.path === "/image-approvals" ? "이미지 승인 작업이 접수되었습니다." : "검수 요청을 처리했습니다.");
            } catch (error) {
                if (!valid() || signal.aborted) return;
                if (accessDenied(error)) { deny(error); return; }
                const code = statusCode(error);
                if (code === undefined || code >= 500) setStored({ confirmation, version, jobId, jobState });
                else setStored(null);
                setNotice(reviewError(error));
            }
            await refresh();
        } catch (error) {
            // The query displays the reload error. Keep any unresolved mutation and its key.
            if (valid() && !signal.aborted && accessDenied(error)) deny(error);
        } finally {
            pending.current = false;
            if (valid() && !signal.aborted) setBusy(false);
        }
    }
    if (detail.isError) return <div role="alert" className="ui-state">{reviewError(detail.error)}{" "}
        <button className="underline" onClick={() => void detail.refetch()}>다시 불러오기</button></div>;
    if (!detail.data) return <p role="status" className="ui-state">제보 상세를 불러오는 중…</p>;
    const head = detail.data.submission;
    const currentScope = !!stored && sameReview(stored, head.version, head.approvalJob?.id)
        && stored.jobState === head.approvalJob?.state;
    const uncertain = currentScope ? stored.confirmation : null;
    async function clear() {
        if (!stored || pending.current) return;
        pending.current = true;
        const valid = guard();
        const signal = scope.current?.signal;
        setBusy(true);
        try {
            await refresh();
            if (valid() && signal?.aborted === false) setNotice("");
        } catch (error) {
            if (valid() && signal?.aborted === false && accessDenied(error)) deny(error);
        } finally {
            pending.current = false;
            if (valid() && signal?.aborted === false) setBusy(false);
        }
    }
    const visibleNotice = stored && !currentScope ? "" : notice;
    return <>
        {visibleNotice && <p role="status" className="ui-panel p-4">{visibleNotice}</p>}
        {String(head.owner) === returnMember && <Link className="inline-flex min-h-11 items-center underline"
            href={`/admin/members/${returnMember}?tab=submissions${classification ? "&class=" + classification : ""}`}>회원 제보 목록으로</Link>}
        <DetailWorkspace key={`${head.version}:${head.approvalJob?.id}:${head.approvalJob?.active}`} detail={detail.data}
            commit={value => void commit(value)} stored={uncertain} busy={busy} clear={() => void clear()} />
    </>;
}
