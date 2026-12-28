"use client";

import Link from "next/link";
import { useEffect, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { accountClasses, adminMemberError, listAdminMembers, memberKinds, memberStatuses, type MemberFilter } from "@/app/api/adminMembers";
import { useAdminDenied } from "./AdminBoundary";
import AdminPageHeading from "./AdminPageHeading";
import { loginMethods, MemberStatusLabel } from "./MemberMetadata";

const initial: MemberFilter = {
    q: "", status: "", kind: "", accountClass: "", method: "", onboarded: "", admin: "", from: "", through: "", sort: "NEWEST",
};
type Position = { filter: MemberFilter; cursors: number[] };
const positionKey = ["admin-member-directory-position"];
const booleanOptions = { true: "예", false: "아니요" };
const dropdowns = [
    ["status", "회원 상태", memberStatuses], ["accountClass", "계정 분류", accountClasses],
    ["method", "인증 수단", { PASSWORD: "이메일·비밀번호", GOOGLE: "Google", NAVER: "NAVER", DEMO: "체험" }],
    ["kind", "회원 종류", memberKinds], ["onboarded", "온보딩 완료", booleanOptions], ["admin", "관리자 권한", booleanOptions],
    ["sort", "정렬", { NEWEST: "최근 가입순", OLDEST: "오래된 가입순", NUMBER: "회원번호순" }],
] as const;

export default function MemberDirectory({ classification }: { classification?: string }) {
    const deny = useAdminDenied();
    const cache = useQueryClient();
    const [position, setPosition] = useState<Position>(() => cache.getQueryData<Position>([...positionKey, classification])
        ?? { filter: { ...initial, accountClass: classification ?? "" }, cursors: [0] });
    const [draft, setDraft] = useState(position.filter);
    const after = position.cursors.at(-1) ?? 0;
    const list = useQuery({
        queryKey: ["admin-members", position.filter, after],
        queryFn: async ({ signal }) => {
            try { return await listAdminMembers(position.filter, after, signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    function move(next: Position) {
        setPosition(next);
        cache.setQueryData([...positionKey, classification], next);
    }
    useEffect(() => {
        if (list.isSuccess && /^#member-\d+$/.test(window.location.hash)) {
            document.getElementById(window.location.hash.slice(1))?.scrollIntoView({ block: "nearest" });
        }
    }, [list.isSuccess]);

    return <>
        <AdminPageHeading title="회원 관리" description="회원의 계정 상태, 서비스 이용 기록과 관리 이력을 확인합니다." />
        <form className="ui-panel grid grid-cols-2 gap-3 p-4 text-sm md:grid-cols-3" onSubmit={event => {
            event.preventDefault();
            move({ filter: { ...draft, q: draft.q.trim() }, cursors: [0] });
        }}>
            <label className="col-span-full grid min-w-0 gap-1">닉네임, 이메일 또는 회원 번호
                <input className="ui-input" value={draft.q} maxLength={255} placeholder="닉네임 또는 이메일"
                    onChange={event => setDraft({ ...draft, q: event.target.value })} />
            </label>
            {dropdowns.map(([key, label, values]) => <label key={key} className="grid min-w-0 gap-1">{label}
                <select className="ui-input" value={draft[key]} onChange={event => setDraft({ ...draft, [key]: event.target.value })}>
                    {key !== "sort" && <option value="">전체</option>}
                    {Object.entries(values).map(([value, title]) => <option value={value} key={value}>{title}</option>)}
                </select>
            </label>)}
            {(["from", "through"] as const).map(key => <label className="grid min-w-0 gap-1" key={key}>{key === "from" ? "가입 시작일" : "가입 종료일"}
                <input type="date" className="ui-input min-w-0" value={draft[key]} onChange={event => setDraft({ ...draft, [key]: event.target.value })} />
            </label>)}
            <div className="col-span-full flex flex-wrap justify-end gap-2">
                <button type="button" className="ui-button-secondary" onClick={() => {
                    setDraft(initial); move({ filter: initial, cursors: [0] });
                }}>초기화</button>
                <button className="ui-button">검색</button>
            </div>
        </form>
        {list.isPending ? <p role="status" className="ui-state">회원 목록을 불러오는 중…</p> :
            list.isError ? <div role="alert" className="ui-state space-y-3"><p>{adminMemberError(list.error)}</p>
                <button className="ui-button-secondary" onClick={() => void list.refetch()}>다시 불러오기</button></div> :
            !list.data.items.length ? <p className="ui-state">검색 조건에 맞는 회원이 없습니다.</p> :
            <ul className="ui-panel divide-y divide-stone-200 px-4" aria-label="회원 목록">
                {list.data.items.map(member => <li id={"member-" + member.id} key={member.id}
                    className="grid min-w-0 gap-2 py-3 text-sm sm:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)_minmax(0,1fr)_auto] sm:items-center">
                    <div className="min-w-0 [overflow-wrap:anywhere]">
                        <p className="font-semibold">{member.name || (member.status === "WITHDRAWN" ? "탈퇴 회원" : "이름 미등록")}</p>
                        {member.email && <p className="text-stone-700">{member.email}</p>}
                        <p className="text-xs text-stone-600">#{member.id} · {member.joinedAt?.slice(0, 10) ?? "가입일 미기록"}</p>
                    </div>
                    <div><MemberStatusLabel status={member.status} /><p className="mt-1">{accountClasses[member.accountClass]}{member.kind === "DEMO" && " · 체험"}</p></div>
                    <div className="text-stone-700">{loginMethods(member)}<p>{member.onboarded ? "온보딩 완료" : "완료 기록 없음"}{member.admin && " · 관리자"}</p></div>
                    <Link className="ui-button-secondary w-fit" aria-label={"회원 #" + member.id}
                        href={`/admin/members/${member.id}${classification ? "?class=" + classification : ""}`}>상세</Link>
                </li>)}
            </ul>}
        <nav aria-label="회원 목록 페이지" className="flex flex-wrap items-center gap-3">
            <button className="ui-button-secondary" disabled={position.cursors.length < 2 || list.isFetching}
                onClick={() => move({ ...position, cursors: position.cursors.slice(0, -1) })}>이전 페이지</button>
            <span aria-live="polite" className="text-sm">{position.cursors.length}페이지</span>
            <button className="ui-button-secondary" disabled={list.data?.nextAfter == null || list.isFetching} onClick={() => {
                const next = list.data?.nextAfter;
                if (next != null) move({ ...position, cursors: [...position.cursors, next] });
            }}>다음 페이지</button>
        </nav>
    </>;
}
