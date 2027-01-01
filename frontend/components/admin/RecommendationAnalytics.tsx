"use client";

import Link from "next/link";
import { useState, type ReactNode } from "react";
import { failureReasons, getRecommendationAnalytics, scopes, type Analytics, type ObservationAnalytics, type Scope } from "@/app/api/adminRecommendations";
import AdminPageHeading from "./AdminPageHeading";
import { formatCount, PeriodFields, QueryError, rate, recentPeriod, ScopeField, useRecommendationQuery } from "./RecommendationAdminUi";

function Metrics({ rows }: { rows: [string, ReactNode][] }) {
    return <dl className="grid grid-cols-2 gap-x-4 gap-y-3 text-sm sm:grid-cols-3">
        {rows.map(([label, value]) => <div key={label} className="min-w-0">
            <dt className="text-stone-600">{label}</dt><dd className="break-words text-base font-semibold tabular-nums">{value}</dd>
        </div>)}
    </dl>;
}

function Dashboard({ data }: { data: Analytics }) {
    const { totals, days, foods, sakes, timing, cache, observation } = data;
    const failures = totals.failed + totals.timedOut;
    const terminal = totals.completed + failures;
    const maximum = Math.max(1, ...days.map(day => day.requested));
    return <>
        <section className="ui-panel space-y-3 p-4 sm:p-6" aria-labelledby="recommendation-totals">
            <h2 id="recommendation-totals" className="text-lg font-semibold">추천 이용 현황</h2>
            <p className="text-sm text-stone-600">{data.from} ~ {data.through} (KST) · {scopes[data.scope]}</p>
            <Metrics rows={[
                ["요청", formatCount(totals.requested)], ["완료", formatCount(totals.completed)], ["처리 중", formatCount(totals.reserved)],
                ["실패", formatCount(totals.failed)], ["시간 초과", formatCount(totals.timedOut)], ["고유 이용 회원", formatCount(totals.members)],
                ["성공률", rate(totals.completed, terminal)], ["실패율 (시간 초과 포함)", rate(failures, terminal)],
                ["확정 크레딧 사용량", formatCount(totals.spent)],
            ]} />
            <p className="text-sm text-stone-600">성공률과 실패율은 완료·실패·시간 초과 요청을 기준으로 계산합니다.</p>
        </section>
        <section className="ui-panel space-y-3 p-4 sm:p-6" aria-labelledby="recommendation-trend">
            <h2 id="recommendation-trend" className="text-lg font-semibold">일별 추천 요청</h2>
            <div className="flex h-24 items-end gap-px border-b border-stone-300" aria-hidden="true">
                {days.map(day => <div key={day.date} className="flex-1 bg-stone-600"
                    style={{ height: (100 * day.requested / maximum) + "%" }} />)}
            </div>
            <div className="flex justify-between gap-2 text-xs text-stone-600"><span>{data.from}</span><span>{data.through}</span></div>
            <details className="text-sm">
                <summary className="cursor-pointer py-2 font-medium">일별 수치 보기</summary>
                <table className="w-full text-right tabular-nums"><thead><tr>
                    <th scope="col" className="text-left">날짜</th><th scope="col">요청</th><th scope="col">완료</th>
                    <th scope="col">실패*</th><th scope="col">처리 중</th>
                </tr></thead><tbody>{days.map(day => <tr key={day.date} className="border-t border-stone-200">
                    <th scope="row" className="py-1 text-left font-normal">{day.date}</th>
                    <td>{day.requested}</td><td>{day.completed}</td><td>{day.failed + day.timedOut}</td><td>{day.reserved}</td>
                </tr>)}</tbody></table>
                <p className="mt-2 text-stone-600">*시간 초과 포함</p>
            </details>
        </section>
        <div className="grid min-w-0 gap-4 xl:grid-cols-2">
            <section className="ui-panel min-w-0 space-y-3 p-4" aria-labelledby="popular-foods">
                <h2 id="popular-foods" className="text-lg font-semibold">인기 음식</h2>
                <p className="text-sm text-stone-600">인식 가능한 보존 음식명 상위 20개 · 음식→사케 요청 {formatCount(data.foodRequests)}건 기준</p>
                {foods.length === 0 ? <p className="text-sm text-stone-600">집계할 음식명이 없습니다.</p> :
                    <table className="w-full table-fixed text-sm tabular-nums">
                        <thead><tr className="text-right"><th scope="col" className="w-2/5 text-left">음식</th>
                            <th scope="col">요청</th><th scope="col">완료</th><th scope="col">비중</th></tr></thead>
                        <tbody>{foods.map((food, index) => <tr key={food.label} className="border-t border-stone-200 text-right">
                            <th scope="row" className="break-words py-2 pr-1 text-left font-medium">{index + 1}. {food.label}</th>
                            <td>{formatCount(food.requested)}</td><td>{formatCount(food.completed)}</td><td>{rate(food.requested, data.foodRequests)}</td>
                        </tr>)}</tbody>
                    </table>}
            </section>
            <section className="ui-panel min-w-0 space-y-3 p-4" aria-labelledby="popular-sakes">
                <h2 id="popular-sakes" className="text-lg font-semibold">사케 추천 노출</h2>
                <p className="text-sm text-stone-600">보존 중인 추천 결과 기준 상위 20개</p>
                {sakes.length === 0 ? <p className="text-sm text-stone-600">집계할 추천 사케가 없습니다.</p> :
                    <ol className="divide-y divide-stone-200">{sakes.map(sake => <li key={sake.sakeNo} className="space-y-1 py-2 text-sm">
                        <p className="break-words font-medium">{sake.savedName || "사케 #" + sake.sakeNo}</p>
                        <p className="text-stone-600">노출 {formatCount(sake.appearances)} · 고유 요청 {formatCount(sake.requests)} ·
                            1위 {formatCount(sake.firstPlace)} · 평균 {formatCount(sake.averageRank)}위</p>
                        {sake.catalogExists && <Link className="underline underline-offset-4" href={"/admin/sakes/" + sake.sakeNo}>현재 사케 정보</Link>}
                    </li>)}</ol>}
            </section>
        </div>
        <section className="ui-panel space-y-3 p-4 sm:p-6" aria-labelledby="recommendation-observability">
            <h2 id="recommendation-observability" className="text-lg font-semibold">처리 시간과 공용 캐시</h2>
            <p className="text-sm text-stone-600">완료 요청의 최초 기록부터 완료까지 걸린 시간입니다. 초 단위 표본 {formatCount(timing.samples)}건입니다.</p>
            <Metrics rows={[["평균", formatCount(timing.averageSeconds)], ["p50", formatCount(timing.p50Seconds)],
                ["p95", formatCount(timing.p95Seconds)]]} />
            <p className="border-t border-stone-200 pt-3 text-sm text-stone-600">조회 시점의 전체 공용 평가 캐시 상태입니다. 기간·계정 분류 필터가 적용되지 않습니다.</p>
            <Metrics rows={[["유효 평가", formatCount(cache.ready)], ["평가 선점", formatCount(cache.pending)], ["만료 행", formatCount(cache.expired)]]} />
            <p className="text-sm text-stone-600">미수집 지표 · 실제 청구 비용</p>
        </section>
        <ObservationReport report={observation} total={totals.requested} />
    </>;
}

const latencyLabels: Record<string, string> = { REQUEST: "요청 전체", CACHE_REUSE: "공용 캐시 재사용 요청",
    WITH_PROVIDER: "외부 호출이 있는 요청", PROVIDER: "Gemini 전송~응답 헤더" };

function ObservationReport({ report, total }: { report?: ObservationAnalytics; total: number }) {
    const coverage = report?.coverage;
    if (!report || !coverage?.observed) return <section className="ui-panel space-y-2 p-4 sm:p-6">
        <h2 className="text-lg font-semibold">추천 요청 관측</h2>
        <p className="text-sm text-stone-600">전체 {formatCount(total)}건 중 관측 표본이 없습니다. 적중률과 호출량을 산출할 수 없습니다.</p>
        {report?.failures.length ? <p className="text-sm text-stone-600">
            실패·시간 초과 중 미관측 {formatCount(report.failures.find(row => row.type === "UNOBSERVED")?.requests ?? 0)}건
        </p> : null}
    </section>;
    const { usage, models, latency, failures, days } = report;
    const cacheSamples = coverage.hit + coverage.miss + coverage.recheckHit;
    const peak = Math.max(1, ...days.map(day => day.attempts));
    return <section className="ui-panel space-y-5 p-4 sm:p-6" aria-labelledby="recommendation-samples">
        <div className="space-y-2">
            <h2 id="recommendation-samples" className="text-lg font-semibold">추천 요청 관측</h2>
            <p className="text-sm text-stone-600">전체 {formatCount(total)}건 중 관측 {formatCount(coverage.observed)}건 ·
                미관측 {formatCount(total - coverage.observed)}건 · 전송 불완전 {formatCount(coverage.observed - coverage.completeTransport)}건</p>
        </div>
        <div className="space-y-2 border-t border-stone-200 pt-4">
            <h3 className="font-semibold">공용 캐시 효율</h3>
            <Metrics rows={[["캐시 대상", coverage.cacheEligible], ["즉시 적중", coverage.hit], ["미적중", coverage.miss],
                ["재확인 후 재사용", coverage.recheckHit], ["오류", coverage.cacheError],
                ["대상 아님", coverage.notApplicable], ["캐시 미관측", coverage.cacheUnobserved],
                ["적중률", rate(coverage.hit, cacheSamples)],
                ["재사용률", rate(coverage.hit + coverage.recheckHit, cacheSamples)]]} />
            <p className="text-sm text-stone-600">분모는 즉시 적중·미적중·재확인 후 재사용의 합입니다. 재사용률은 즉시 적중과 재확인 후 재사용을 합산합니다.</p>
        </div>
        <div className="space-y-2 border-t border-stone-200 pt-4">
            <h3 className="font-semibold">Gemini 사용량</h3>
            <Metrics rows={[["관측된 전송", usage.attempts], ["HTTP 성공", usage.succeeded], ["실패", usage.failed],
                ["재시도", usage.retries], ["시간 초과", usage.timeouts], ["요청 제한 (429)", usage.limited],
                ["관측 요청당 전송", formatCount(coverage.completeTransport ? coverage.completeAttempts / coverage.completeTransport : null)],
                ["외부 호출 없이 완료", coverage.withoutCalls], ["공용 캐시 재사용으로 완료", coverage.reusedWithoutCalls],
                ["기존 결과 재사용으로 완료", coverage.legacyWithoutCalls]]} />
            <p className="text-sm text-stone-600">평균 전송은 전송 관측이 완전한 요청 기준입니다. HTTP 성공은 공급자 응답 상태입니다.</p>
            <div className="flex h-16 items-end gap-px border-b border-stone-300" aria-hidden="true">
                {days.map(day => <div key={day.date} className="flex-1 bg-stone-600"
                    style={{ height: (100 * day.attempts / peak) + "%" }} />)}
            </div>
            <details className="text-sm">
                <summary className="cursor-pointer py-2 font-medium">일별 Gemini 전송 수치 보기 (KST)</summary>
                <dl className="divide-y divide-stone-200">{days.map(day => <div key={day.date} className="flex justify-between gap-2 py-1">
                    <dt>{day.date}</dt><dd>{day.observed ? formatCount(day.attempts) : "미수집"}</dd>
                </div>)}</dl>
            </details>
        </div>
        <div className="space-y-2 border-t border-stone-200 pt-4">
            <h3 className="font-semibold">토큰 사용량</h3>
            <Metrics rows={[["입력", formatCount(usage.inputTokens)], ["출력", formatCount(usage.outputTokens)],
                ["전체", formatCount(usage.totalTokens)], ["캐시", formatCount(usage.cachedTokens)],
                ["추론", formatCount(usage.thoughtTokens)], ["기본 토큰 정보 누락 전송", usage.missingUsage]]} />
            {models.length > 0 && <details className="text-sm">
                <summary className="cursor-pointer py-2 font-medium">모델별 전송과 토큰 보기</summary>
                <ul className="divide-y divide-stone-200">{models.map(model => <li key={model.model ?? "unknown"} className="space-y-2 py-2">
                    <p className="break-words font-medium">{model.model ?? "모델 미수집"}</p>
                    <Metrics rows={[["전송", model.attempts], ["입력", formatCount(model.inputTokens)], ["출력", formatCount(model.outputTokens)],
                        ["전체", formatCount(model.totalTokens)], ["캐시", formatCount(model.cachedTokens)],
                        ["추론", formatCount(model.thoughtTokens)], ["토큰 정보 누락", model.missingUsage]]} />
                </li>)}</ul>
            </details>}
        </div>
        <div className="space-y-2 border-t border-stone-200 pt-4">
            <h3 className="font-semibold">처리 시간 표본</h3>
            <ul className="divide-y divide-stone-200 text-sm">{latency.map(row => <li key={row.metric} className="space-y-2 py-2">
                <p className="font-medium">{latencyLabels[row.metric]} · {formatCount(row.samples)}건</p>
                <Metrics rows={[["평균 (ms)", formatCount(row.averageMillis)], ["p50 (ms)", formatCount(row.p50Millis)],
                    ["p95 (ms)", formatCount(row.p95Millis)]]} />
            </li>)}</ul>
        </div>
        <div className="space-y-2 border-t border-stone-200 pt-4">
            <h3 className="font-semibold">실패 원인</h3>
            <Metrics rows={[["시간 초과 요청", coverage.timedOutRequests],
                ...failures.map((row): [string, ReactNode] => [failureReasons[row.type] ?? row.type, row.requests])]} />
        </div>
    </section>;
}

export default function RecommendationAnalytics() {
    const [filter, setFilter] = useState(() => ({ ...recentPeriod(30), scope: "GENERAL" as Scope }));
    const [applied, setApplied] = useState(filter);
    const query = useRecommendationQuery(["analytics", applied], signal =>
        getRecommendationAnalytics({ from: applied.from, through: applied.through }, applied.scope, signal));

    return <>
        <AdminPageHeading title="추천 이용 통계" description="현재 계정 분류와 보존 중인 요청을 기준으로 집계합니다. 만료된 결과와 탈퇴한 회원의 기록은 집계에서 제외될 수 있습니다." />
        <form className="ui-panel grid gap-3 p-4 text-sm sm:grid-cols-2 lg:grid-cols-3" onSubmit={event => {
            event.preventDefault();
            if (filter.from === applied.from && filter.through === applied.through && filter.scope === applied.scope) void query.refetch();
            else setApplied(filter);
        }}>
            <div className="col-span-full flex flex-wrap gap-2" aria-label="빠른 기간 선택">
                {[7, 30, 90].map(days => <button key={days} className="ui-button-secondary" type="button" onClick={() => {
                    const selected = { ...recentPeriod(days), scope: filter.scope };
                    setFilter(selected);
                    setApplied(selected);
                }}>최근 {days}일</button>)}
            </div>
            <PeriodFields period={filter} change={period => setFilter({ ...filter, ...period })} />
            <ScopeField scope={filter.scope} change={scope => setFilter({ ...filter, scope })} />
            <div className="col-span-full"><button className="ui-button" disabled={query.isFetching}>조회</button></div>
        </form>
        {query.isPending && <p className="ui-state" role="status">추천 통계를 집계하고 있습니다…</p>}
        {query.isError && <QueryError error={query.error} retry={() => void query.refetch()} />}
        {query.isSuccess && <Dashboard data={query.data} />}
    </>;
}
