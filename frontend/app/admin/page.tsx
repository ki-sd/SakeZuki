"use client";

import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { getDashboard, type Dashboard } from "@/app/api/dashboard";
import { useAdminDenied } from "@/components/admin/AdminBoundary";
import { useAdminSections } from "@/components/admin/AdminNavigation";

const count = new Intl.NumberFormat("ko-KR");
const stamp = new Intl.DateTimeFormat("ko-KR", {
    timeZone: "Asia/Seoul", dateStyle: "medium", timeStyle: "medium", hour12: false,
});

function Summary({ title, rows }: { title: string; rows: [string, number][] }) {
    return <section>
        <h2 className="mb-2 font-semibold">{title}</h2>
        <dl className="divide-y divide-stone-100 text-sm">
            {rows.map(([label, value]) => <div key={label} className="flex justify-between gap-2 py-2">
                <dt className="text-stone-600">{label}</dt>
                <dd className="font-medium">{count.format(value)}</dd>
            </div>)}
        </dl>
    </section>;
}

function Trends({ days }: Pick<Dashboard, "days">) {
    return <section className="ui-panel p-5">
        <h2 className="font-semibold">최근 30일 추이</h2>
        <div className="mt-4 grid gap-6 sm:grid-cols-2">
            {(["signups", "requests"] as const).map(field => {
                const peak = Math.max(...days.map(day => day[field]));
                return <figure key={field} className="min-w-0 text-sm">
                    <figcaption className="flex justify-between text-stone-600">
                        {field === "signups" ? "신규 가입" : "추천 요청"}
                        {peak > 0 && <span>일 최대 {count.format(peak)}</span>}
                    </figcaption>
                    {peak === 0 ? <p className="py-8 text-center text-stone-500">해당 기간 기록이 없습니다.</p> :
                        <div aria-hidden="true">
                            <div className="mt-3 flex h-24 items-end gap-1 border-b border-stone-300">
                                {days.map(day => <div key={day.date} title={day.date + " · " + count.format(day[field])}
                                    className={`flex-1 rounded-t-sm ${field === "signups" ? "bg-teal-800" : "bg-stone-600"}`}
                                    style={{ height: day[field] / peak * 100 + "%" }} />)}
                            </div>
                            <div className="mt-1 flex justify-between text-xs text-stone-500">
                                {[0, 14, 29].map(i => <span key={i}>{days[i].date.slice(5).replace("-", "/")}</span>)}
                            </div>
                        </div>}
                </figure>;
            })}
        </div>
        <details className="mt-4 border-t border-stone-200 text-sm">
            <summary className="cursor-pointer pt-3 font-medium">일별 수치 보기</summary>
            <table className="mt-3 w-full text-right">
                <thead><tr><th className="text-left">날짜 (KST)</th><th>신규 가입</th><th>추천 요청</th></tr></thead>
                <tbody>{days.map(day => <tr className="border-t border-stone-100" key={day.date}>
                    <th scope="row" className="py-1 text-left font-normal">{day.date}</th>
                    <td>{count.format(day.signups)}</td><td>{count.format(day.requests)}</td>
                </tr>)}</tbody>
            </table>
        </details>
    </section>;
}

function Metrics({ data }: { data: Dashboard }) {
    const { members, signups, catalog, requests, reviews, credits } = data;
    return <>
        <Trends days={data.days} />
        <div className="ui-panel grid gap-x-10 gap-y-5 p-5 sm:grid-cols-2">
            <Summary title="회원 현황" rows={[["전체 계정", members.total], ["활성", members.active],
                ["온보딩 완료", members.onboarded], ["최근 7일 가입", signups.last7], ["최근 30일 가입", signups.last30]]} />
            <Summary title="추천 이용 현황" rows={[["최근 7일 요청", requests.last7], ["최근 30일 요청", requests.last30],
                ["30일 내 요청 중 성공", data.completed30], ["실패·시간 초과", data.failed30],
                ["처리 중", requests.last30 - data.completed30 - data.failed30]]} />
            <Summary title="사케 데이터" rows={[["등록 사케", catalog.total], ["양조장", catalog.breweries],
                ["이미지 있음", catalog.withImage], ["이미지 없음", catalog.withoutImage]]} />
            <Summary title="크레딧 현황" rows={[["지급", credits.issued], ["사용 확정", credits.spent],
                ["만료·탈퇴 소멸", credits.expired], ["유효 잔액", credits.valid]]} />
            <Summary title="제보 검수" rows={[["검수 대기", reviews.pending], ["보완 요청", reviews.revision],
                ["승인", reviews.approved], ["반려", reviews.rejected]]} />
            <div className="text-sm leading-6 text-stone-600">
                <h2 className="mb-2 font-semibold text-stone-800">집계 기준</h2>
                <p>오늘을 포함한 한국 시간 기준입니다. 현재 보관 중인 기록만 집계하므로 탈퇴 정리 후 수치가 달라질 수 있습니다.</p>
                <p className="mt-2">추천 요청에는 차감 면제와 캐시 이용이 포함됩니다. 무료 재열람은 제외합니다.</p>
            </div>
        </div>
    </>;
}

export default function AdminPage() {
    const sections = useAdminSections();
    const deny = useAdminDenied();
    const query = useQuery({
        queryKey: ["admin-dashboard"], staleTime: Infinity,
        queryFn: async ({ signal }) => {
            try { return await getDashboard(signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const data = query.isSuccess ? query.data : undefined;
    const highlights: [string, number][] = data ? [["활성 회원", data.members.active], ["오늘 가입", data.signups.today],
        ["등록 사케", data.catalog.total], ["오늘 추천 요청", data.requests.today], ["검수 대기", data.reviews.pending]] : [];
    return <div className="space-y-5 tabular-nums">
        <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
                <h1 className="text-2xl font-semibold">대시보드</h1>
                {data && <p className="mt-1 text-xs text-stone-600" aria-live="polite">{stamp.format(data.asOfEpoch * 1000)} KST 기준</p>}
            </div>
            <button type="button" className="ui-button-secondary" disabled={query.isFetching} onClick={() => void query.refetch()}>
                {query.isFetching ? "조회 중…" : "새로고침"}
            </button>
        </div>
        {query.isPending && <p className="ui-state" role="status">현황을 불러오는 중입니다.</p>}
        {query.isError && <p className="ui-state" role="alert">현황을 불러오지 못했습니다. 새로고침해 주세요.</p>}
        {data && <dl className="ui-panel grid grid-cols-2 gap-4 p-5 sm:grid-cols-5">
            {highlights.map(([label, value]) => <div key={label}>
                <dt className="text-sm text-stone-600">{label}</dt>
                <dd className="mt-1 break-all text-2xl font-semibold">{count.format(value)}</dd>
            </div>)}
        </dl>}
        <section>
            <h2 className="font-semibold">처리할 업무</h2>
            <div className="mt-2 flex flex-wrap items-center gap-x-5 gap-y-1 text-sm">
                {sections.map(({ href, title }) => <Link key={href} href={href}
                    className="inline-flex min-h-11 flex-wrap items-center gap-2 rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2">
                    <span className="font-medium underline underline-offset-4">{title}</span>
                    {data && href === "/admin/submissions" && <span className="text-stone-600">
                        대기 {count.format(data.reviews.pending)} · 보완 요청 {count.format(data.reviews.revision)}
                    </span>}
                </Link>)}
            </div>
        </section>
        {data && <Metrics data={data} />}
    </div>;
}
