"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { creditStates, recommendationRoot, scopes, searchRecommendations, statuses,
    type Cursor, type ListFilter } from "@/app/api/adminRecommendations";
import AdminPageHeading from "./AdminPageHeading";
import { formatTime, PeriodFields, QueryError, recentPeriod, ScopeField, useRecommendationQuery } from "./RecommendationAdminUi";

type Position = { filter: ListFilter; cursors: (Cursor | null)[] };
const positionKey = ["admin-recommendation-directory-position"];
const blank = (): ListFilter => ({ ...recentPeriod(30), scope: "ALL", status: "", memberNo: "", food: "", requestId: "" });

export default function RecommendationDirectory() {
    const cache = useQueryClient();
    const [position, setPosition] = useState<Position>(() => cache.getQueryData<Position>(positionKey)
        ?? { filter: blank(), cursors: [null] });
    const [draft, setDraft] = useState(position.filter);
    const after = position.cursors.at(-1) ?? null;
    const list = useRecommendationQuery(["search", position.filter, after],
        signal => searchRecommendations(position.filter, after, signal));
    function move(next: Position) {
        setPosition(next);
        cache.setQueryData(positionKey, next);
    }
    useEffect(() => {
        if (list.isSuccess && /^#request-[\da-f-]{36}$/i.test(window.location.hash)) {
            document.getElementById(window.location.hash.slice(1))?.scrollIntoView({ block: "nearest" });
        }
    }, [list.isSuccess]);

    return <>
        <AdminPageHeading title="추천 내역" description="보존 중인 요청과 추천 당시의 결과, 크레딧 처리 내역을 조회합니다." />
        <form className="ui-panel grid gap-3 p-4 text-sm sm:grid-cols-2 xl:grid-cols-3" onSubmit={event => {
            event.preventDefault();
            move({ filter: { ...draft, food: draft.food.trim(), requestId: draft.requestId.trim() }, cursors: [null] });
        }}>
            <PeriodFields period={draft} change={period => setDraft({ ...draft, ...period })} />
            <ScopeField scope={draft.scope} change={scope => setDraft({ ...draft, scope })} />
            <label className="grid min-w-0 gap-1">처리 상태
                <select className="ui-input" value={draft.status} onChange={e => setDraft({ ...draft, status: e.target.value })}>
                    <option value="">전체 상태</option>
                    {Object.entries(statuses).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                </select>
            </label>
            <label className="grid min-w-0 gap-1">회원번호
                <input className="ui-input" inputMode="numeric" pattern="[1-9][0-9]*" maxLength={19}
                    value={draft.memberNo} onChange={e => setDraft({ ...draft, memberNo: e.target.value })} />
            </label>
            <label className="grid min-w-0 gap-1">음식명
                <input className="ui-input" value={draft.food} maxLength={120} onChange={e => setDraft({ ...draft, food: e.target.value })} />
            </label>
            <label className="grid min-w-0 gap-1 sm:col-span-2">요청 식별자
                <input className="ui-input" value={draft.requestId} maxLength={36}
                    pattern="[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
                    onChange={e => setDraft({ ...draft, requestId: e.target.value })} />
            </label>
            <div className="col-span-full flex flex-wrap gap-2">
                <button className="ui-button" disabled={list.isFetching}>검색</button>
                <button type="button" className="ui-button-secondary" onClick={() => {
                    const filter = blank();
                    setDraft(filter);
                    move({ filter, cursors: [null] });
                }}>초기화</button>
            </div>
        </form>
        <p className="text-sm text-stone-600">{position.filter.from} ~ {position.filter.through} · {scopes[position.filter.scope]}</p>
        {list.isPending && <p className="ui-state" role="status">추천 목록을 불러오고 있습니다…</p>}
        {list.isError && <QueryError error={list.error} retry={() => void list.refetch()} />}
        {list.isSuccess && list.data.items.length === 0 && <p className="ui-state">검색 조건에 맞는 추천 요청이 없습니다.</p>}
        {list.isSuccess && list.data.items.length > 0 && <>
            <ul className="ui-panel divide-y divide-stone-200">
                {list.data.items.map(row => <li key={row.id} id={"request-" + row.id}
                    className="grid min-w-0 gap-3 p-4 text-sm sm:grid-cols-2 lg:grid-cols-[2fr_1fr_1fr]">
                    <div className="min-w-0 space-y-1">
                        <Link className="block break-words font-semibold underline underline-offset-4" href={recommendationRoot + "/" + row.id}>
                            {row.kind === "FOOD" ? "사케로 음식 추천" : row.input ?? "음식 입력 열람 불가"}
                        </Link>
                        <p className="break-all text-xs text-stone-600" aria-label="요청 식별자">{row.id}</p>
                        <p className="text-stone-600">{formatTime(row.createdAt)}</p>
                    </div>
                    <div className="min-w-0 break-words">
                        <p>{row.displayName || "이름 미기록"} <span className="text-stone-600">#{row.memberNo}</span></p>
                        <p className="text-stone-600">{row.demo ? "체험 계정 · " : ""}{scopes[row.accountClass]}</p>
                    </div>
                    <div>
                        <p className="font-medium">{statuses[row.status]}{row.resultCount == null ? "" : " · " + row.resultCount + "건"}</p>
                        <p className="text-stone-600">{creditStates[row.creditState]}{row.charged == null ? "" : " · " + row.charged + "크레딧"}</p>
                    </div>
                </li>)}
            </ul>
        </>}
        <div className="flex flex-wrap items-center gap-2">
            <button className="ui-button-secondary" disabled={position.cursors.length <= 1 || list.isFetching}
                onClick={() => move({ ...position, cursors: position.cursors.slice(0, -1) })}>이전 페이지</button>
            <span className="text-sm" aria-live="polite">{position.cursors.length}페이지</span>
            <button className="ui-button-secondary" disabled={!list.data?.next || list.isFetching}
                onClick={() => { if (list.data?.next) move({ ...position, cursors: [...position.cursors, list.data.next] }); }}>
                다음 페이지
            </button>
        </div>
    </>;
}
