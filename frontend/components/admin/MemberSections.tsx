"use client";

import Link from "next/link";
import { useState, type ReactNode } from "react";
import { useQuery } from "@tanstack/react-query";
import {
    accountClasses, adminMemberError, memberActions, memberReasons, memberStatuses, readMemberSection,
    type AdminMember, type Audit, type Credits, type PairingDetail, type Pairings, type Preferences, type Profile, type Submissions,
} from "@/app/api/adminMembers";
import { submissionDate } from "@/commons/submission-date";
import { useAdminDenied } from "./AdminBoundary";
import { loginMethods } from "./MemberMetadata";
import { AdminPreview } from "./RevisionReview";
import { reviewLabels } from "./review-state";

const dateTime = new Intl.DateTimeFormat("ko-KR", { timeZone: "Asia/Seoul", dateStyle: "medium", timeStyle: "short" });
const epoch = (seconds: number | null) => seconds == null ? "미기록" : dateTime.format(seconds * 1000);
const requestStatus: Record<string, string> = { RESERVED: "처리 중", COMPLETED: "완료", FAILED: "실패", TIMED_OUT: "시간 초과" };
const ledgerKinds: Record<string, string> = { GRANT: "지급", RESERVE: "예약", COMMIT: "사용 확정", REFUND: "반환",
    EXPIRE: "만료", WITHDRAW_EXPIRE: "탈퇴 소멸" };
const stages: Record<string, string> = { OPTIONAL: "선택 온보딩", PROFILE: "프로필", PREFERENCES: "취향",
    EXPERIENCE: "추천 체험", VERIFICATION_PENDING: "확인 대기", COMPLETE: "완료" };
const tastes: Record<string, string> = { SWEET: "달콤한 맛", DRY: "드라이한 맛", UMAMI: "감칠맛", NONE: "선호 없음", UNSURE: "잘 모르겠음" };
const purposes: Record<string, string> = { PAIRING: "음식 페어링", EXPLORING: "사케 탐색", NONE: "목적 없음", UNSURE: "잘 모르겠음" };
const creditSources: Record<string, string> = { ONBOARDING_FREE: "온보딩 무료", LEGACY: "기존 지급분" };
const roleLabels: Record<string, string> = { ROLE_ADMIN: "관리자", ROLE_USER: "회원" };

function SectionData<T>({ id, path, params, children }: {
    id: string; path: string; params?: Record<string, string | number | undefined>; children: (data: T) => ReactNode;
}) {
    const deny = useAdminDenied();
    const query = useQuery({
        queryKey: ["admin-member-data", id, path, params],
        queryFn: async ({ signal }) => {
            try { return await readMemberSection<T>(id, path, signal, params); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    if (query.isPending) return <p role="status" className="ui-state">기록을 조회하고 있습니다…</p>;
    if (query.isError) return <div role="alert" className="ui-state space-y-2"><p>{adminMemberError(query.error)}</p>
        <button className="ui-button-secondary" onClick={() => void query.refetch()}>다시 조회</button></div>;
    return children(query.data);
}

function Facts({ values }: { values: [string, ReactNode][] }) {
    return <dl className="grid gap-x-8 gap-y-3 text-sm sm:grid-cols-2">
        {values.map(([label, value]) => <div key={label} className="grid min-w-0 grid-cols-[auto_minmax(0,1fr)] gap-3 border-b border-stone-100 pb-2">
            <dt className="text-stone-600">{label}</dt><dd className="min-w-0 text-right [overflow-wrap:anywhere]">{value ?? "미기록"}</dd>
        </div>)}
    </dl>;
}

function Panel({ title, children }: { title: string; children: ReactNode }) {
    return <section className="ui-panel min-w-0 space-y-3 p-4 sm:p-5">
        <h2 className="font-semibold">{title}</h2>{children}
    </section>;
}

function Paging({ current, next, setPage }: { current: number; next: number | null; setPage: (page: number) => void }) {
    if (!current && next == null) return null;
    return <nav className="flex flex-wrap items-center gap-2" aria-label="내역 페이지">
        <button className="ui-button-secondary" disabled={!current} onClick={() => setPage(current - 1)}>이전</button>
        <span className="text-sm">{current + 1}페이지</span>
        <button className="ui-button-secondary" disabled={next == null} onClick={() => { if (next != null) setPage(next); }}>다음</button>
    </nav>;
}

function MemberList({ children }: { children: ReactNode[] }) {
    return children.length ? <ul className="divide-y divide-stone-200 border-y border-stone-200">{children}</ul>
        : <p className="ui-state">보존된 기록이 없습니다.</p>;
}

export function MemberProfile({ member }: { member: AdminMember }) {
    return <Panel title="계정 및 인증 정보">
        <SectionData<Profile> id={String(member.id)} path="profile">{data => <Facts values={[
            ["회원번호", "#" + member.id], ["표시 이름", member.name], ["이메일", member.email],
            ["가입일 (KST)", member.joinedAt?.replace("T", " ")], ["계정 상태", memberStatuses[member.status]],
            ["계정 분류", accountClasses[member.accountClass]], ["현재 인증 수단", loginMethods(member)],
            ["역할", data.roles.map(role => roleLabels[role] ?? role).join(", ") || "기록 없음"],
            ["최초 무료 혜택", member.status === "WITHDRAWN" ? "열람 제한" : data.initialGranted ? "지급됨" : data.initialLimited ? "재가입 혜택 제한" : "지급 기록 없음"],
            ["보존 중인 최근 세션 발급", epoch(data.lastRetainedSessionAt)], ["활성 세션", member.sessions + "개"],
            ["탈퇴 확정", member.withdrawnAt ? epoch(member.withdrawnAt) : null],
        ]} />}</SectionData>
    </Panel>;
}

export function MemberPreferences({ id, required }: { id: string; required: boolean }) {
    return <Panel title="취향 및 온보딩">
        <SectionData<Preferences | null> id={id} path="preferences">{data => <>{data ? <Facts values={[
            ["진행 단계", stages[data.stage] ?? data.stage], ["완료 일시", epoch(data.completedAt)],
            ["맛 선호", data.taste ? tastes[data.taste] ?? data.taste : "미설정"],
            ["이용 목적", data.purpose ? purposes[data.purpose] ?? data.purpose : "미설정"], ["개인화 동의", data.personalization ? "동의" : "동의 없음"],
        ]} /> : <p>{required ? "온보딩 진행 및 취향 기록이 아직 없습니다." : "저장된 온보딩·취향 기록이 없습니다."}</p>}
            <SectionData<Profile> id={id} path="profile">{profile => <p className="text-sm">최초 무료 혜택 · {
                profile.initialGranted ? "지급됨" : profile.initialLimited ? "재가입 혜택 제한" : "지급 기록 없음"}</p>}</SectionData></>}
        </SectionData>
    </Panel>;
}

export function MemberCredits({ id }: { id: string }) {
    const [page, setPage] = useState(0);
    return <Panel title="크레딧과 원장">
        <SectionData<Credits> id={id} path="credits" params={{ page }}>{data => <>
            <Facts values={[
                ["기록 잔액", data.current.accountPresent ? data.current.balance : "계정 없음"],
                ["현재 사용 가능", data.current.accountPresent ? data.current.availableBalance : null],
                ["예약 중", data.totals.reserved], ["누적 지급", data.totals.issued], ["사용 확정", data.totals.spent],
                ["반환", data.totals.refunded], ["만료·탈퇴 소멸", data.totals.expired], ["현재 운영자 면제", data.operatorExempt ? "적용" : "미적용"],
                ["오늘 남은 무료 한도", data.current.freeRemainingToday + " / " + data.current.freeDailyLimit], ["무료 지급분 만료 예정", epoch(data.current.freeExpiresAtEpoch)],
            ]} />
            <MemberList>{data.ledger.items.map(entry => <li key={entry.id} className="grid min-w-0 gap-1 py-3 text-sm sm:grid-cols-[minmax(0,1fr)_auto]">
                <div className="min-w-0 [overflow-wrap:anywhere]">
                    <p className="font-medium">{ledgerKinds[entry.kind] ?? entry.kind}{entry.source && " · " + (creditSources[entry.source] ?? entry.source)}</p>
                    <p className="text-stone-600">{epoch(entry.at)}{entry.reference && " · 근거 " + entry.reference}</p>
                </div><p className="tabular-nums">수량 {entry.amount ?? "미기록"} · 잔액 {entry.balanceAfter}</p>
            </li>)}</MemberList>
            <Paging current={page} next={data.ledger.next} setPage={setPage} />
        </>}</SectionData>
    </Panel>;
}

export function MemberPairings({ id }: { id: string }) {
    const [page, setPage] = useState(0);
    const [selected, setSelected] = useState("");
    if (selected) return <Panel title="페어링 요청 상세">
        <button className="ui-button-secondary" onClick={() => setSelected("")}>페어링 목록</button>
        <SectionData<PairingDetail> id={id} path={"pairings/" + encodeURIComponent(selected)}>{data => <>
            <Facts values={[
                ["요청 번호", data.request.id], ["요청 일시", epoch(data.request.createdAt)],
                [data.request.kind === "SAKE" ? "음식 입력" : "선택 사케", data.selectedSake?.nameKo ?? data.selectedSake?.nameJa ?? data.request.input],
                ["처리 상태", requestStatus[data.request.status]], ["사용 확정", data.request.charged],
                ["예약 수량", data.request.reserved], ["반환 원장", data.request.refunded ? "있음" : "기록 없음"],
                ["개인화", data.request.personalized ? "적용 기록 있음" : "미기록"],
                ["캐시·생성 방식", "미기록"], ["결과 만료", epoch(data.request.expiresAt)],
            ]} />
            {!data.request.snapshotAvailable && <p className="ui-state">{data.request.status === "COMPLETED"
                ? "결과가 만료되었거나 정리되었습니다." : "저장된 추천 결과가 없습니다."}</p>}
            {data.selectedSake?.catalogExists && <Link href={"/admin/sakes/" + data.selectedSake.sakeNo}
                className="underline text-sm">현재 선택 사케 보기</Link>}
            {data.results.length > 0 && <ol className="divide-y divide-stone-200">
                {data.results.map((result, i) => <li className="space-y-1 py-3 text-sm [overflow-wrap:anywhere]" key={i}>
                    <strong>{i + 1}. {result.nameKo ?? result.nameJa ?? "이름 미기록"}</strong>
                    {result.nameJa && result.nameKo && <p lang="ja">{result.nameJa}</p>}
                    {result.brewery && <p>{result.brewery}</p>}{result.reason && <p>{result.reason}</p>}
                    {result.catalogExists ? <Link className="underline" href={"/admin/sakes/" + result.sakeNo}>현재 상품 상세</Link>
                        : result.sakeNo != null && <p>현재 상품 연결 없음</p>}
                </li>)}
            </ol>}
        </>}</SectionData>
    </Panel>;
    return <Panel title="페어링 이용 내역">
        <p className="text-sm text-stone-600">보존 중인 요청을 집계합니다. 무료 재열람과 공개 예시는 포함되지 않습니다.</p>
        <SectionData<Pairings> id={id} path="pairings" params={{ page }}>{data => <>
            <Facts values={[["요청", data.usage.total], ["완료", data.usage.completed], ["실패·시간 초과", data.usage.failed],
                ["처리 중", data.usage.reserved], ["크레딧 사용", data.usage.spent], ["최근 요청", epoch(data.usage.lastAt)]]} />
            <MemberList>{data.requests.items.map(item => <li key={item.id} className="flex flex-wrap items-center justify-between gap-2 py-3 text-sm">
                <div className="min-w-0 [overflow-wrap:anywhere]">
                    <p className="font-medium">{item.kind === "SAKE" ? item.input ?? "입력 보존 기간 종료" : "사케 기반 음식 추천"}</p>
                    <p>{epoch(item.createdAt)} · {requestStatus[item.status]} · 결과 {item.resultCount ?? "미기록"}
                        {item.charged != null && " · 사용 " + item.charged}{item.refunded && " · 반환"}
                        {item.personalized && " · 개인화 적용"}</p>
                </div>
                <button className="ui-button-secondary" onClick={() => setSelected(item.id)}>요청 상세</button>
            </li>)}</MemberList>
            <Paging current={page} next={data.requests.next} setPage={setPage} />
        </>}</SectionData>
    </Panel>;
}

export function MemberSubmissions({ id, classification }: { id: string; classification?: string }) {
    const [filter, setFilter] = useState({ status: "", from: "", through: "" });
    const [applied, setApplied] = useState(filter);
    const [preview, setPreview] = useState("");
    const [page, setPage] = useState(0);
    return <Panel title="사케 제보">
        <form className="grid gap-2 text-sm sm:grid-cols-2 lg:grid-cols-4 lg:items-end" onSubmit={event => {
            event.preventDefault(); setApplied(filter); setPage(0); setPreview("");
        }}>
            <label className="grid min-w-0 gap-1">검수 상태<select className="ui-input" value={filter.status}
                onChange={e => setFilter({ ...filter, status: e.target.value })}>
                <option value="">전체</option>{Object.entries(reviewLabels).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
            </select></label>
            <label className="grid min-w-0 gap-1">제보 시작일<input className="ui-input min-w-0" type="date" value={filter.from}
                onChange={e => setFilter({ ...filter, from: e.target.value })} /></label>
            <label className="grid min-w-0 gap-1">제보 종료일<input className="ui-input min-w-0" type="date" value={filter.through}
                onChange={e => setFilter({ ...filter, through: e.target.value })} /></label>
            <button className="ui-button">조회</button>
        </form>
        <SectionData<Submissions> id={id} path="submissions" params={{ page, status: applied.status || undefined,
            from: applied.from || undefined, through: applied.through || undefined }}>{data => <>
            <Facts values={[["전체 제보", data.totals.total], ["검수 대기", data.totals.pending], ["보완 요청", data.totals.revision],
                ["승인", data.totals.approved], ["반려", data.totals.rejected], ["취소", data.totals.cancelled]]} />
            <MemberList>{data.requests.items.map(row => <li key={row.id} className="space-y-1 py-3 text-sm [overflow-wrap:anywhere]">
                <p className="font-medium">{row.nameKo ?? row.nameJa ?? "이름 미기록"}{row.nameKo && row.nameJa && " · " + row.nameJa}</p>
                <p>{reviewLabels[row.status as keyof typeof reviewLabels] ?? row.status}{row.brewery && " · " + row.brewery}{row.attachment && " · 비공개 첨부"}</p>
                <p className="text-stone-600">접수 {submissionDate(row.createdAt)} · 수정 {submissionDate(row.updatedAt)}</p>
                {row.reviewedAt && <p>검수 {submissionDate(row.reviewedAt)}{row.reviewer && " · 관리자 #" + row.reviewer}</p>}
                {row.reason && <p>{row.reason}</p>}
                {row.attachment && preview === row.id && <AdminPreview id={row.id} asset={row.attachment} />}
                <div className="flex flex-wrap gap-2">
                    <Link className="ui-button-secondary" href={`/admin/submissions/${row.id}?member=${id}${classification ? "&class=" + classification : ""}`}>
                        {row.status === "PENDING" ? "제보 검수" : "제보 상세"}</Link>
                    {row.attachment && <button className="ui-button-secondary" aria-expanded={preview === row.id}
                        onClick={() => setPreview(preview === row.id ? "" : row.id)}>
                        {preview === row.id ? "미리보기 닫기" : "첨부 미리보기"}
                    </button>}
                    {row.sakeNo && <Link className="ui-button-secondary" href={"/admin/sakes/" + row.sakeNo}>승인 상품</Link>}
                </div>
            </li>)}</MemberList>
            <Paging current={page} next={data.requests.next} setPage={next => { setPage(next); setPreview(""); }} />
        </>}</SectionData>
    </Panel>;
}

export function MemberAudit({ id }: { id: string }) {
    const [page, setPage] = useState(0);
    return <Panel title="관리 이력">
        <SectionData<Audit> id={id} path="audit" params={{ page }}>{data => <>
            <MemberList>{data.items.map(row => <li className="space-y-1 py-3 text-sm" key={row.id}>
                <div className="flex flex-wrap justify-between gap-2"><strong>{memberActions[row.operation] ?? row.operation}</strong><span>{epoch(row.at)}</span></div>
                <p>{row.actor == null ? "관리자 정보 미보존" : "관리자 #" + row.actor} · {memberReasons[row.reason] ?? row.reason}</p>
                <p>{row.beforeClass && row.afterClass ? accountClasses[row.beforeClass] + " → " + accountClasses[row.afterClass] :
                    memberStatuses[row.beforeStatus] + " → " + memberStatuses[row.afterStatus]}
                    {row.revokedCount > 0 && " · 세션 " + row.revokedCount + "개 폐기"}</p>
            </li>)}</MemberList>
            <Paging current={page} next={data.next} setPage={setPage} />
        </>}</SectionData>
    </Panel>;
}
