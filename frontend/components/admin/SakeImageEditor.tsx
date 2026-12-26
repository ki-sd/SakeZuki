"use client";

import Link from "next/link";
import { useCallback, useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { approveSakeImage, cancelSakeImage, previewSakeImage, readImageRights, readSakeImage, removeSakeImage, retrySakeImage,
    imageSources, rightsRoot, startSakeImage, uploadSakeImage, type RightsItem, type SakeImageStatus } from "@/app/api/adminSakes";
import { statusCode } from "@/app/api/admin-review";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import SakeImage from "@/components/sake/SakeImage";
import { useAdminDenied } from "./AdminBoundary";
import { RightsSummary } from "./SakeDirectory";

export type ImageDraft = { file: File | null; source: string };
export const emptyImageDraft: ImageDraft = { file: null, source: "" };

function useObjectUrl(blob: Blob | null) {
    const [preview, setPreview] = useState<{ blob: Blob; url: string }>();
    useEffect(() => {
        if (!blob) return;
        const next = URL.createObjectURL(blob);
        let active = true;
        queueMicrotask(() => { if (active) setPreview({ blob, url: next }); });
        return () => {
            active = false;
            URL.revokeObjectURL(next);
        };
    }, [blob]);
    return blob && preview?.blob === blob ? preview.url : "";
}

function ImageBox(props: { src: string | null; label: string }) {
    return <ImageFigure key={props.src ?? ""} {...props} />;
}

function ImageFigure({ src, label }: { src: string | null; label: string }) {
    const [failed, setFailed] = useState(false);
    const markUnavailable = useCallback(() => setFailed(true), []);
    return <figure className="min-w-0 space-y-2">
        <figcaption className="text-sm font-medium">{label}</figcaption>
        <div className="relative h-40 max-w-40 overflow-hidden rounded border border-stone-200 bg-stone-50">
            <SakeImage src={src} alt={label} onUnavailable={markUnavailable} />
        </div>
        {failed && <p role="status" className="text-sm text-stone-600">이미지를 불러오지 못했습니다.</p>}
    </figure>;
}

export function SakeImageFile({ draft, onChange, disabled }: {
    draft: ImageDraft; onChange: (next: ImageDraft) => void; disabled?: boolean;
}) {
    const input = useRef<HTMLInputElement>(null);
    const [invalid, setInvalid] = useState(false);
    const url = useObjectUrl(draft.file);
    function select(file: File | null) {
        const bad = !!file && (!["image/jpeg", "image/png"].includes(file.type) || file.size > 10 * 1024 * 1024);
        setInvalid(bad);
        onChange({ ...draft, file: bad ? null : file });
        if (bad && input.current) input.current.value = "";
    }
    return <fieldset disabled={disabled} className="min-w-0 space-y-3">
        <legend className="font-medium">새 이미지</legend>
        <div className="rounded-md border border-dashed border-stone-400 bg-stone-50 p-4"
            onDragOver={event => event.preventDefault()}
            onDrop={event => {
                event.preventDefault();
                if (disabled) return;
                if (input.current) input.current.value = "";
                select(event.dataTransfer.files[0] ?? null);
            }}>
            <p className="mb-2 text-sm text-stone-600">파일을 여기에 놓거나 아래에서 선택하세요.</p>
            <label className="block text-sm">JPEG 또는 PNG 파일 · 최대 10 MiB
                <input ref={input} type="file" accept="image/jpeg,image/png,.jpg,.jpeg,.png"
                    className="ui-input mt-1 block w-full min-w-0"
                    onChange={event => select(event.target.files?.[0] ?? null)} />
            </label>
        </div>
        {invalid && <p role="alert" className="text-sm text-red-700">10 MiB 이하의 JPEG 또는 PNG 파일을 선택해 주세요.</p>}
        {draft.file && <>
            <p className="break-all text-sm">{draft.file.name} · {Math.max(1, Math.ceil(draft.file.size / 1024))} KiB</p>
            <ImageBox src={url} label="선택한 파일 미리보기" />
            <button type="button" className="ui-button-secondary" onClick={() => {
                onChange(emptyImageDraft);
                if (input.current) input.current.value = "";
            }}>파일 선택 취소</button>
        </>}
        <label className="block text-sm">이미지 출처 URL
            <input className="ui-input mt-1 w-full" type="url" maxLength={1000} value={draft.source}
                onChange={event => onChange({ ...draft, source: event.target.value })} />
        </label>
    </fieldset>;
}

export default function SakeImageEditor({ no, title, initial = emptyImageDraft, readOnly = false, visible = true, rightsHref }: {
    no: number; title?: string; initial?: ImageDraft; readOnly?: boolean; visible?: boolean; rightsHref?: string;
}) {
    const deny = useAdminDenied();
    const result = useQuery({
        queryKey: ["admin-sake-image", no], enabled: visible,
        queryFn: async ({ signal }) => {
            try { return await readSakeImage(no,signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const rights = useQuery({
        queryKey: ["admin-image-rights-detail", String(no)],
        enabled: visible && result.data?.removalEnabled === true,
        queryFn: async ({ signal }) => {
            try { return await readImageRights(String(no), signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    return <section id="primary-image" className="ui-panel min-w-0 space-y-4 p-5">
        <h2 className="font-semibold">대표 이미지</h2>
        {result.isPending && <p role="status">이미지 상태를 조회하고 있습니다…</p>}
        {result.isError && <p role="alert">이미지 상태를 확인할 수 없습니다.{" "}
            <button className="underline" onClick={() => void result.refetch()}>다시 조회</button></p>}
        {result.data && <Editor no={no} title={title} state={result.data} initial={initial} readOnly={readOnly} rightsHref={rightsHref} rightsItem={rights.isSuccess ? rights.data?.item : undefined} />}
    </section>;
}

function Editor({ no, title, state, initial, readOnly, rightsHref, rightsItem }: {
    no: number; title?: string; state: SakeImageStatus; initial: ImageDraft; readOnly: boolean; rightsHref?: string; rightsItem?: RightsItem;
}) {
    const deny = useAdminDenied();
    const guard = useSessionGuard();
    const cache = useQueryClient();
    const [draft, setDraft] = useState(initial);
    const [evidence, setEvidence] = useState("");
    const [until, setUntil] = useState("");
    const [reason, setReason] = useState("");
    const [pendingAction, setPendingAction] = useState<"upload" | "approve" | "remove" | null>(null);
    const dialog = useRef<HTMLDialogElement>(null);
    const inFlight = useRef(false);
    const uploadKey = useRef<string>(null);
    const removeKey = useRef<string>(null);
    const approvalStart = useRef<string>(null);
    const [busy, setBusy] = useState(false);
    const [message, setMessage] = useState("");
    const [error, setError] = useState("");
    const pending = state.pending;
    const preview = useQuery({
        queryKey: ["admin-sake-image-preview", no, pending?.id],
        enabled: !readOnly && state.enabled && !!pending && pending.state !== "UPLOAD",
        queryFn: ({ signal }) => previewSakeImage(no,pending!.id,signal),
        gcTime: 0,
    });
    const previewUrl = useObjectUrl(preview.data ?? null);
    const uploadReady = !!draft.file && (!!pending || !!draft.source.trim());
    const approveReady = pending?.state === "APPROVED" || (!!evidence.trim() && !!previewUrl);
    const validUntil = until ? new Date(until).toISOString() : null;

    function confirm(action: typeof pendingAction) {
        setPendingAction(action);
        dialog.current?.showModal();
    }
    async function perform(action: () => Promise<string>) {
        if (inFlight.current) return;
        inFlight.current = true;
        const active = guard();
        setBusy(true);
        setError("");
        setMessage("");
        try {
            const description = await action();
            if (!active()) return;
            setMessage(description);
            void cache.invalidateQueries({ queryKey: ["admin-sake",String(no)] });
            void cache.invalidateQueries({ queryKey: ["admin-sakes"] });
            void cache.invalidateQueries({ queryKey: ["admin-image-rights"] });
            void cache.invalidateQueries({ queryKey: ["admin-image-rights-detail", String(no)] });
            void cache.invalidateQueries({ queryKey: ["admin-sake-history",no] });
        } catch (cause) {
            if (!active()) return;
            deny(cause);
            setError(statusCode(cause) === 409 ? "현재 이미지나 작업 상태가 달라졌습니다. 다시 조회해 주세요."
                : statusCode(cause) === 422 ? "이미지 형식, 출처 URL 또는 권리 입력을 확인해 주세요."
                : "이미지 요청을 완료하지 못했습니다. 현재 작업을 확인한 뒤 재시도해 주세요.");
        } finally {
            inFlight.current = false;
            if (active()) {
                await cache.invalidateQueries({ queryKey: ["admin-sake-image",no] });
                setBusy(false);
                dialog.current?.close();
            }
        }
    }
    function run() {
        if (pendingAction === "upload" && draft.file) {
            const file = draft.file;
            void perform(async () => {
                const job = pending ?? await startSakeImage(no,uploadKey.current ??= crypto.randomUUID(),state.version,draft.source.trim());
                if (job.state !== "PUBLISHED") await uploadSakeImage(job.id,file);
                setDraft(emptyImageDraft);
                uploadKey.current = null;
                return job.state === "PUBLISHED" ? "이미 등록된 이미지입니다." : "업로드했습니다. 공개 권리를 확인해 주세요.";
            });
        }
        if (pendingAction === "approve" && pending) void perform(async () => {
            if (pending.state === "APPROVED") await retrySakeImage(no,pending.id);
            else await approveSakeImage(no,pending.id,evidence.trim(),approvalStart.current ??= new Date().toISOString(),validUntil);
            setEvidence("");
            setUntil("");
            approvalStart.current = null;
            return "대표 이미지를 공개했습니다.";
        });
        if (pendingAction === "remove" && reason.trim()) void perform(async () => {
            await removeSakeImage(no,removeKey.current ??= crypto.randomUUID(),state.version,reason.trim());
            setReason("");
            removeKey.current = null;
            return "상품의 대표 이미지 연결을 제거했습니다.";
        });
    }

    return <>
        <div className="grid gap-4 sm:grid-cols-2">
            <ImageBox src={state.imageUrl} label={state.imageUrl ? "현재 대표 이미지" : rightsItem?.publicState === "STOPPED" ? "공개 중단된 대표 이미지"
                : state.rightsState ? "공개 이미지 없음" : "대표 이미지 미등록"} />
            <div className="min-w-0 space-y-2 break-words text-sm">
                {rightsItem && <RightsSummary item={rightsItem} />}
                {!rightsItem && state.sourceType && <p>출처 유형 · {imageSources[state.sourceType as keyof typeof imageSources] ?? "확인되지 않은 출처"}</p>}
                {state.sourceUrl && <p className="break-all">출처 URL · {state.sourceUrl}</p>}
                {!rightsItem && state.rightsState && <p>권리 상태 · {state.rightsState === "PUBLIC_WEB" ? "공개 허용" : "현재 공개되지 않음"}</p>}
                {pending && <p>변경 작업 · {pending.expired ? "검수 기한 만료" :
                    pending.state === "UPLOAD" ? "파일 업로드 대기" : pending.state === "REVIEW" ? "공개 권리 검수 대기" : "공개 처리 대기"}</p>}
            </div>
        </div>
        {message && <p role="status">{message}</p>}
        {error && <p role="alert" className="text-sm text-red-700">{error}</p>}
        {!readOnly && !state.enabled && <p className="text-sm text-stone-600">현재 이미지 업로드와 공개 승인을 사용할 수 없습니다.</p>}
        {!readOnly && state.enabled && <div className="space-y-4 border-t border-stone-200 pt-4">
            {(!pending || pending.state === "UPLOAD") && <>
                {pending && <p className="text-sm">같은 파일을 선택해 업로드를 재시도할 수 있습니다.</p>}
                <SakeImageFile draft={draft} onChange={next => { setDraft(next); uploadKey.current = null; }} disabled={busy} />
                <button className="ui-button-secondary" disabled={!uploadReady || busy}
                    onClick={() => confirm("upload")}>검수용 이미지 업로드</button>
            </>}
            {pending && pending.state !== "UPLOAD" && <>
                <ImageBox src={previewUrl} label="검수용 이미지" />
                {preview.isError && <p role="alert">검수용 이미지를 읽을 수 없습니다.{" "}
                    <button className="underline" onClick={() => void preview.refetch()}>다시 조회</button></p>}
                {pending.state === "REVIEW" ? <>
                    <label className="block text-sm">공개 이용 권리 근거
                        <textarea value={evidence} maxLength={500} className="ui-input mt-1 w-full"
                            onChange={event => { setEvidence(event.target.value); approvalStart.current = null; }} />
                    </label>
                    <label className="block text-sm">권리 만료 일시 (선택)
                        <input type="datetime-local" className="ui-input mt-1 block max-w-full" value={until}
                            onChange={event => { setUntil(event.target.value); approvalStart.current = null; }} />
                    </label>
                    <p className="text-sm">공개 이용 허가를 확인한 뒤 승인해 주세요.</p>
                </> : <p className="text-sm">권리 승인이 기록되었습니다. 기존 승인 내용으로 공개를 재시도할 수 있습니다.</p>}
                <button className="ui-button" disabled={!approveReady || busy} onClick={() => confirm("approve")}>
                    {pending.state === "APPROVED" ? "공개 재시도" : "대표 이미지 공개 승인"}
                </button>
            </>}
            {pending && <button className="ui-button-secondary block" disabled={busy}
                onClick={() => void perform(async () => {
                    await cancelSakeImage(no,pending.id);
                    setDraft(emptyImageDraft);
                    return "이미지 작업을 취소했습니다.";
                })}>검수 작업 취소</button>}
        </div>}
        {state.removalEnabled &&
            <div className="flex flex-wrap items-center justify-between gap-2 border-t border-stone-200 pt-4">
                <Link className="ui-button-secondary" href={rightsHref ?? rightsRoot + "/" + no}>이미지 공개 권리 관리</Link>
                {!readOnly && state.removalEnabled && (state.imageUrl || state.rightsState) &&
                    <button className="ui-button-secondary text-red-700" disabled={busy} onClick={() => confirm("remove")}>대표 이미지 제거</button>}
            </div>}
        <dialog ref={dialog} aria-labelledby="sake-image-confirm" onCancel={event => { if (busy) event.preventDefault(); }}
            className="m-auto w-[min(92vw,30rem)] max-h-[85dvh] space-y-4 overflow-y-auto rounded-lg p-5 backdrop:bg-black/40">
            <h3 id="sake-image-confirm" className="font-semibold">대표 이미지 변경 확인</h3>
            <p className="text-sm">{pendingAction === "remove" ? "상품의 대표 이미지 연결을 해제하고 대체 이미지 표시를 차단합니다. R2 파일은 보존·정리 정책에 따라 처리됩니다."
                : pendingAction === "approve" ? "공개 이용 권리를 승인하고 이 상품의 대표 이미지를 변경합니다."
                : "파일을 비공개로 업로드합니다. 현재 공개 이미지는 유지됩니다."}</p>
            {pendingAction === "remove" && <>
                <p className="break-words text-sm font-medium">{title ? title + " · " : ""}상품 #{no}</p>
                <ImageBox src={state.imageUrl} label="제거 대상 대표 이미지" />
                <label className="block text-sm">대표 이미지 제거 사유
                    <input maxLength={500} required className="ui-input mt-1 w-full" value={reason}
                        onChange={event => { setReason(event.target.value); removeKey.current = null; }} />
                </label>
            </>}
            <div className="flex flex-wrap justify-end gap-2">
                <button autoFocus className="ui-button-secondary" disabled={busy} onClick={() => dialog.current?.close()}>돌아가기</button>
                <button className={pendingAction === "remove" ? "ui-button bg-red-800 hover:bg-red-900" : "ui-button"}
                    disabled={busy || (pendingAction === "remove" && !reason.trim())} onClick={run}>{busy ? "처리 중…" : "확정"}</button>
            </div>
        </dialog>
    </>;
}
