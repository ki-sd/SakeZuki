"use client";

import Link from "next/link";
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { adminPath, listReviews, reviewError, type Relation, type ReviewFilter } from "@/app/api/admin-review";
import { submissionDate } from "@/commons/submission-date";
import AdminPageHeading from "./AdminPageHeading";
import { useAdminDenied } from "./AdminBoundary";
import { jobLabels, reviewLabels } from "./review-state";

export function relationName(relation: Relation | null) {
    if (!relation) return "—";
    return [relation.names.ko, relation.names.ja].filter(Boolean).join(" · ") + (relation.proposed ? " (신규 제안)" : "");
}

export default function ReviewList() {
    const deny = useAdminDenied();
    const [filter, setFilter] = useState<ReviewFilter>({ status: "PENDING", sort: "UPDATED", q: "", page: 0 });
    const [text, setText] = useState("");
    const result = useQuery({ queryKey: ["admin-reviews", filter], queryFn: async ({ signal }) => {
        try { return await listReviews(filter, signal); } catch (error) { if (!signal.aborted) deny(error); throw error; }
    } });
    return <>
        <AdminPageHeading title="사케 제보 검수" />
        <form className="ui-panel flex flex-wrap items-end gap-3 p-4" onSubmit={event => {
            event.preventDefault();
            setFilter({ ...filter, q: text.trim(), page: 0 });
        }}>
            <label className="grid gap-1 text-sm">검수 상태
                <select className="ui-input" value={filter.status} onChange={e => setFilter({ ...filter, status: e.target.value as ReviewFilter["status"], page: 0 })}>
                    <option value="">전체</option>
                    {Object.entries(reviewLabels).map(([status, label]) => <option key={status} value={status}>{label}</option>)}
                </select>
            </label>
            <label className="grid gap-1 text-sm">정렬
                <select className="ui-input" value={filter.sort} onChange={e => setFilter({ ...filter, sort: e.target.value as ReviewFilter["sort"], page: 0 })}>
                    <option value="UPDATED">최근 수정</option><option value="CREATED">최근 등록</option>
                </select>
            </label>
            <label className="grid min-w-0 grow basis-40 gap-1 text-sm sm:basis-0">사케 이름
                <input className="ui-input w-full" value={text} maxLength={100} onChange={event => setText(event.target.value)} />
            </label>
            <button className="ui-button-secondary" type="submit">검색</button>
        </form>
        {result.isPending && <p role="status" className="ui-state">제보를 불러오는 중…</p>}
        {result.isError && <div className="ui-state" role="alert">{reviewError(result.error)}{" "}
            <button type="button" className="underline" onClick={() => void result.refetch()}>다시 불러오기</button>
        </div>}
        {result.data?.items.length === 0 && <p className="ui-state">조건에 맞는 제보가 없습니다.</p>}
        {!!result.data?.items.length && <div className="ui-panel min-w-0 p-3 sm:p-4">
            <ul className="divide-y divide-stone-200" aria-label="검수 제보 목록">
                {result.data.items.map(item => <li key={item.id} className="grid min-w-0 gap-2 py-3 text-sm first:pt-0 last:pb-0 lg:grid-cols-[minmax(0,1.5fr)_minmax(0,1.1fr)_minmax(0,1fr)]">
                    <div className="min-w-0 space-y-1 break-words">
                        <Link href={`${adminPath}/${item.id}`} className="line-clamp-2 font-semibold underline underline-offset-4">{item.nameKo || item.nameJa || "이름 없음"}</Link>
                        {item.nameKo && item.nameJa && <p className="line-clamp-2">{item.nameJa}</p>}
                        <p className="break-all font-mono text-xs text-stone-600">{item.id}</p>
                    </div>
                    <div className="min-w-0 space-y-1 break-words">
                        <p className="line-clamp-2">양조장 {relationName(item.brewery)}</p><p className="line-clamp-2">브랜드 {relationName(item.brand)}</p>
                        <p className="text-stone-600">회원 #{item.owner} · 리비전 {item.revision} · {item.hasAttachment ? "이미지 첨부" : "첨부 없음"}</p>
                    </div>
                    <div className="space-y-1">
                        <p className="font-semibold">{reviewLabels[item.status]}{item.approvalJob?.active && " · 승인 진행 중"}</p>
                        {item.approvalJob && <p>{jobLabels[item.approvalJob.state]}</p>}
                        <p className="text-xs text-stone-600">등록 {submissionDate(item.createdAt)}<br />수정 {submissionDate(item.updatedAt)}</p>
                    </div>
                </li>)}
            </ul>
        </div>}
        {(filter.page > 0 || result.data?.hasMore) && <nav className="flex flex-wrap items-center gap-3" aria-label="검수 목록 페이지">
            <button type="button" className="ui-button-secondary" disabled={!filter.page || result.isFetching}
                onClick={() => setFilter({ ...filter, page: filter.page - 1 })}>이전</button>
            <span>{filter.page + 1}페이지</span>
            <button type="button" className="ui-button-secondary" disabled={!result.data?.hasMore || result.isFetching}
                onClick={() => setFilter({ ...filter, page: filter.page + 1 })}>다음</button>
        </nav>}
    </>;
}
