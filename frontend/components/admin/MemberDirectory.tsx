"use client";

import { useQuery } from "@tanstack/react-query";
import Link from "next/link";
import { useEffect, useState } from "react";
import {
    adminMemberError, listAdminMembers, memberKinds, memberStatuses, validMemberNumber,
    type MemberFilter,
} from "@/app/api/adminMembers";
import { useAdminDenied } from "./AdminBoundary";
import { loginMethods, MemberStatusLabel } from "./MemberMetadata";

export default function MemberDirectory() {
    const deny = useAdminDenied();
    const [filter, setFilter] = useState<MemberFilter>({ id: "", status: "", kind: "" });
    const [input, setInput] = useState("");
    const [invalid, setInvalid] = useState(false);
    const [cursors, setCursors] = useState([0]);
    const after = cursors[cursors.length - 1];
    const list = useQuery({ queryKey: ["admin-members", filter, after], queryFn: ({ signal }) => listAdminMembers(filter, after, signal) });
    useEffect(() => { if (list.error) deny(list.error); }, [deny, list.error]);
    function update(next: MemberFilter) { setFilter(next); setCursors([0]); }

    return <section className="ui-panel min-w-0 space-y-5 p-5 sm:p-8">
        <Link href="/admin" className="inline-block text-sm underline underline-offset-4">관리자 홈</Link>
        <h1 className="text-2xl font-semibold">회원 관리</h1>
        <form className="grid items-end gap-3 sm:grid-cols-[minmax(0,1fr)_minmax(0,0.85fr)_minmax(0,0.85fr)_auto]"
            onSubmit={event => {
                event.preventDefault();
                const id = input.trim();
                if (id && !validMemberNumber(id)) { setInvalid(true); return; }
                setInvalid(false); update({ ...filter, id });
            }}>
            <label className="grid gap-1.5 text-sm font-medium">회원 번호
                <input className="ui-input w-full" inputMode="numeric" placeholder="예 1024" value={input}
                    aria-invalid={invalid} aria-describedby={invalid ? "member-number-error" : undefined}
                    onChange={event => { setInput(event.target.value); setInvalid(false); }} />
            </label>
            <label className="grid gap-1.5 text-sm font-medium">회원 상태
                <select className="ui-input w-full" value={filter.status} onChange={event => update({ ...filter, status: event.target.value as MemberFilter["status"] })}>
                    <option value="">전체 상태</option>
                    {Object.entries(memberStatuses).map(([value, title]) => <option value={value} key={value}>{title}</option>)}
                </select>
            </label>
            <label className="grid gap-1.5 text-sm font-medium">회원 종류
                <select className="ui-input w-full" value={filter.kind} onChange={event => update({ ...filter, kind: event.target.value as MemberFilter["kind"] })}>
                    <option value="">전체 종류</option>
                    {Object.entries(memberKinds).map(([value, title]) => <option value={value} key={value}>{title}</option>)}
                </select>
            </label>
            <button className="ui-button">검색</button>
        </form>
        {invalid && <p role="alert" id="member-number-error" className="text-sm text-red-800">유효한 회원 번호를 입력해 주세요.</p>}
        {list.isPending ? <p role="status" className="ui-state">회원 목록을 불러오는 중…</p> :
            list.isError ? <div role="alert" className="ui-state space-y-3"><p>{adminMemberError(list.error)}</p>
                <button className="ui-button-secondary" onClick={() => void list.refetch()}>다시 불러오기</button></div> :
            list.data.items.length === 0 ? <p className="ui-state">검색 조건에 맞는 회원이 없습니다.</p> :
            <ul className="divide-y divide-stone-200 border-y border-stone-200">
                {list.data.items.map(member => <li key={member.id} className="grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-4 gap-y-2 py-4 text-sm md:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_minmax(0,1.25fr)_auto]">
                    <Link href={`/admin/members/${member.id}`} className="min-w-0 break-all font-semibold underline underline-offset-4">회원 #{member.id}</Link>
                    <div className="flex flex-wrap justify-end gap-2 md:justify-start">
                        <span className="py-1 text-xs text-stone-600">{memberKinds[member.kind]}</span><MemberStatusLabel status={member.status} />
                    </div>
                    <p className="min-w-0 break-keep text-stone-700">{loginMethods(member)}</p>
                    <p className="text-right tabular-nums">활성 세션 {member.sessions}개</p>
                </li>)}
            </ul>}
        <nav aria-label="회원 목록 페이지" className="flex flex-wrap items-center gap-3">
            <button className="ui-button-secondary" disabled={cursors.length < 2 || list.isFetching}
                onClick={() => setCursors(previous => previous.slice(0, -1))}>이전 페이지</button>
            <span aria-live="polite" className="text-sm tabular-nums">{cursors.length}페이지</span>
            <button className="ui-button-secondary" disabled={list.data?.nextAfter == null || list.isFetching} onClick={() => {
                const next = list.data?.nextAfter;
                if (next != null) setCursors(previous => [...previous, next]);
            }}>다음 페이지</button>
        </nav>
    </section>;
}
