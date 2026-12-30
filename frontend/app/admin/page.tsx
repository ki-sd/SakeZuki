"use client";

import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { getDashboard, type Dashboard } from "@/app/api/dashboard";
import AdminPageHeading from "@/components/admin/AdminPageHeading";
import { useAdminDenied } from "@/components/admin/AdminBoundary";
import { useAdminSections } from "@/components/admin/AdminNavigation";
import { rate } from "@/components/admin/RecommendationAdminUi";

const count = new Intl.NumberFormat("ko-KR");
const stamp = new Intl.DateTimeFormat("ko-KR", {
    timeZone: "Asia/Seoul", dateStyle: "medium", timeStyle: "medium", hour12: false,
});

function Summary({ title, rows }: { title: string; rows: [string, number | string][] }) {
    return <section>
        <h2 className="mb-2 font-semibold">{title}</h2>
        <dl className="divide-y divide-stone-100 text-sm">
            {rows.map(([label, value]) => <div key={label} className="flex justify-between gap-2 py-2">
                <dt className="text-stone-600">{label}</dt>
                <dd className="font-medium">{typeof value === "number" ? count.format(value) : value}</dd>
            </div>)}
        </dl>
    </section>;
}

function Trends({ days }: Pick<Dashboard, "days">) {
    return <section className="ui-panel p-5">
        <h2 className="font-semibold">일반 회원 최근 30일 추이</h2>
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
    const { members, accounts, catalog, requests, reviews, credits, service } = data;
    return <>
        <Trends days={service.days} />
        <div className="ui-panel grid gap-x-10 gap-y-5 p-5 sm:grid-cols-2">
            <Summary title="일반 서비스 회원" rows={[["일반 회원", accounts.general], ["이용 가능", accounts.available],
                ["온보딩 완료", accounts.onboarded], ["이용 정지", accounts.suspended],
                ["최근 30일 가입", service.signups.last30]]} />
            <Summary title="전체 보존 계정" rows={[["전체 계정", members.total], ["정상 상태", members.active],
                ["이용 정지", accounts.allSuspended], ["탈퇴 후 정리 대상", accounts.withdrawn],
                ["일반 분류", accounts.classifiedGeneral], ["운영 계정", accounts.operations], ["테스트 계정", accounts.tests], ["미분류", accounts.unclassified],
                ["체험 (분류와 중첩)", accounts.demos]]} />
            <Summary title="일반 회원 페어링" rows={[["최근 7일 요청", service.requests.last7],
                ["최근 30일 요청", service.requests.last30], ["완료", service.completed30], ["실패·시간 초과", service.failed30],
                ["성공률", rate(service.completed30, service.completed30 + service.failed30)],
                ["처리 중", service.requests.last30 - service.completed30 - service.failed30]]} />
            <Summary title="전체 시스템 페어링 요청" rows={[["최근 30일 전체 요청", requests.last30],
                ["완료", data.completed30], ["실패·시간 초과", data.failed30], ["최근 30일 운영·테스트 요청", data.internalRequests.last30]]} />
            <Summary title="사케 데이터" rows={[["등록 사케", catalog.total], ["양조장", catalog.breweries],
                ["이미지 있음", catalog.withImage], ["이미지 없음", catalog.withoutImage]]} />
            <Summary title="전체 크레딧" rows={[["지급", credits.issued], ["사용 확정", credits.spent],
                ["만료·탈퇴 소멸", credits.expired], ["유효 잔액", credits.valid]]} />
            <Summary title="일반 회원 크레딧" rows={[["지급", service.credits.issued], ["사용 확정", service.credits.spent],
                ["만료·소멸", service.credits.expired], ["유효 잔액", service.credits.valid]]} />
            <Summary title="제보 검수" rows={[["검수 대기", reviews.pending], ["보완 요청", reviews.revision],
                ["승인", reviews.approved], ["반려", reviews.rejected]]} />
            <div className="text-sm leading-6 text-stone-600">
                <h2 className="mb-2 font-semibold text-stone-800">집계 기준</h2>
                <p>오늘을 포함한 한국 시간 기준입니다. 현재 분류로 보존 중인 과거 기록을 집계하므로 재분류나 탈퇴 정리 후 수치가 달라질 수 있습니다.</p>
                <p className="mt-2">추천 요청에는 차감 면제와 캐시 이용이 포함됩니다. 무료 재열람은 제외합니다. 공급자 호출 수와 비용은 이 화면에 집계되지 않습니다.</p>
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
    const highlights: [string, number][] = data ? [["이용 가능 일반 회원", data.accounts.available], ["오늘 일반 회원 가입", data.service.signups.today],
        ["등록 사케", data.catalog.total], ["오늘 일반 회원 추천", data.service.requests.today], ["검수 대기", data.reviews.pending]] : [];
    return <div className="space-y-5 tabular-nums">
        <AdminPageHeading title="대시보드" action={
            <button type="button" className="ui-button-secondary" disabled={query.isFetching} onClick={() => void query.refetch()}>
                {query.isFetching ? "조회 중…" : "새로고침"}
            </button>
        }>
            {data && <p className="text-xs text-stone-600" aria-live="polite">{stamp.format(data.asOfEpoch * 1000)} KST 기준</p>}
        </AdminPageHeading>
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
                {!!data?.accounts.unclassified && sections.some(section => section.href === "/admin/members") &&
                    <Link href="/admin/members?class=UNCLASSIFIED" className="inline-flex min-h-11 items-center underline underline-offset-4">
                        미분류 계정 {count.format(data.accounts.unclassified)}개
                    </Link>}
            </div>
        </section>
        {data && <Metrics data={data} />}
    </div>;
}
