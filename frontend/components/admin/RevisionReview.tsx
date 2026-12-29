"use client";

import { useEffect, useState } from "react";
import Image from "next/image";
import { captureSession, requireSession } from "@/app/api/auth";
import { readAdminImage, reviewError, type ReviewRevision } from "@/app/api/admin-review";
import { submissionDate } from "@/commons/submission-date";
import { rangeFields, textFields } from "@/components/submissions/SubmissionForm";
import { useAdminDenied } from "./AdminBoundary";
import { relationName } from "./ReviewList";
import { displayValue, hasChanged } from "./review-state";

function revisionFields(revision: ReviewRevision) {
    const { data, brewery, brand, attachment } = revision;
    const names = (group: "brewery" | "brand", label: string) => {
        const choice = data[group];
        const current = group === "brewery" ? brewery : brand;
        return [
            [label, current ? relationName(current) : choice?.existingNo ? "기존 연결 · 이름 확인 불가" : null],
            [label + " 연결 번호", choice?.existingNo],
            [label + " 제안 가나", choice?.proposed?.kana],
        ] as const;
    };
    return [
        ["사케 일본어", data.sake.ja], ["사케 한국어", data.sake.ko], ["사케 가나", data.sake.kana],
        ...names("brewery", "양조장"), ...names("brand", "브랜드"),
        ...textFields.map(([key, label]) => [label, data[key]] as const),
        ...rangeFields.map(([key, label]) => [label, data[key]] as const),
        ["용량 (ml)", data.capacityMl], ["출처 URL", data.sourceUrl], ["추가 설명", data.notes],
        ["첨부", attachment?.id], ["사용자 권리 설명", data.imageRights], ["사용자 공개 동의", data.imageConsent],
    ] as const;
}

export function AdminPreview({ id, asset }: { id: string; asset: string }) {
    const deny = useAdminDenied();
    const [preview, setPreview] = useState<string | null>(null);
    const [error, setError] = useState("");
    useEffect(() => {
        const scope = new AbortController();
        const origin = captureSession();
        let url: string | null = null;
        void readAdminImage(id, asset, scope.signal).then(blob => {
            if (scope.signal.aborted) return;
            requireSession(origin);
            url = URL.createObjectURL(blob);
            setPreview(url);
        }).catch(failure => {
            if (scope.signal.aborted) return;
            deny(failure);
            setError(reviewError(failure));
        });
        return () => { scope.abort(); if (url) URL.revokeObjectURL(url); };
    }, [id, asset, deny]);
    if (error) return <p role="alert" className="text-sm">{error}</p>;
    if (!preview) return <p role="status" className="text-sm">비공개 이미지 확인 중…</p>;
    return <Image unoptimized src={preview} alt="관리자용 비공개 제보 이미지" width={260} height={240}
        className="h-auto max-h-64 w-auto max-w-full rounded border border-stone-200 object-contain" />;
}

export default function RevisionReview({ id, current, history }: { id: string; current: ReviewRevision; history: ReviewRevision[] }) {
    const [comparison, setComparison] = useState(history.some(item=>item.number===1) ? 1 : current.number);
    const [shown, setShown] = useState(false);
    const prior = history.find(item => item.number === comparison);
    const oldFields = prior ? revisionFields(prior) : [];
    const attachment = current.attachment;
    return <section className="ui-panel min-w-0 space-y-4 p-4 sm:p-6" aria-labelledby="revision-title">
        <h2 id="revision-title" className="text-xl font-semibold">리비전 {current.number} 검토</h2>
        <p className="text-sm">{current.authorRole === "ADMIN" ? "관리자" : "제보자"} #{current.authorNo} · {submissionDate(current.createdAt)}</p>
        {!!history.length && <label className="grid max-w-xs gap-1 text-sm">비교할 리비전
            <select className="ui-input" value={comparison} onChange={event => setComparison(Number(event.target.value))}>
                <option value={current.number}>비교 안 함</option>
                {history.map(item => <option key={item.number} value={item.number}>{item.number===1 ? "제보 원본 · " : ""}리비전 {item.number}</option>)}
            </select>
        </label>}
        <dl className="divide-y divide-stone-200">
            {revisionFields(current).map(([label, value], index) => {
                const old = oldFields[index]?.[1];
                const changed = !!prior && hasChanged(old, value);
                return <div key={label} className={`grid min-w-0 gap-1 px-2 py-2 text-sm sm:grid-cols-[11rem_minmax(0,1fr)] ${changed ? "bg-amber-50" : ""}`}>
                    <dt className="font-medium">{label}{changed && <span className="ml-2 text-xs text-amber-900">변경</span>}</dt>
                    <dd className="min-w-0 whitespace-pre-wrap break-words [overflow-wrap:anywhere]">
                        {changed && <span className="block text-stone-600">이전 · {displayValue(old)}</span>}{displayValue(value)}
                    </dd>
                </div>;
            })}
        </dl>
        {attachment && <div className="space-y-2 border-t border-stone-200 pt-4">
            <h3 className="font-semibold">비공개 첨부</h3>
            <p className="text-sm">첨부 {attachment.status ?? "확인 불가"} · 저장 {attachment.stagingState ?? "확인 불가"} · 권리 {attachment.rightsState ?? "판단 없음"}</p>
            {attachment.previewUrl ? <>
                <button className="ui-button-secondary" type="button" aria-expanded={shown} onClick={() => setShown(!shown)}>
                    {shown ? "미리보기 닫기" : "비공개 이미지 미리보기"}
                </button>
                {shown && <AdminPreview id={id} asset={attachment.id} />}
            </> : <p className="text-sm">현재 이 이미지를 열람할 수 없습니다.</p>}
        </div>}
    </section>;
}
