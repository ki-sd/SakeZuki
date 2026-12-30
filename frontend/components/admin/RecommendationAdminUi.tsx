"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useQuery } from "@tanstack/react-query";
import { adminMemberError } from "@/app/api/adminMembers";
import { recommendationRoot, scopes, type Period, type Scope } from "@/app/api/adminRecommendations";
import { useAdminDenied } from "./AdminBoundary";

const seoulDate = new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Seoul", year: "numeric", month: "2-digit", day: "2-digit" });
const seoulTime = new Intl.DateTimeFormat("ko-KR", { timeZone: "Asia/Seoul", dateStyle: "medium", timeStyle: "short" });
const number = new Intl.NumberFormat("ko-KR", { maximumFractionDigits: 2 });

export const formatCount = (value: number | null) => value === null ? "미기록" : number.format(value);
export const formatTime = (epoch: number) => seoulTime.format(epoch * 1000);
export const rate = (part: number, total: number) => total > 0 ? number.format(100 * part / total) + "%" : "—";

export function recentPeriod(days: number): Period {
    const now = Date.now();
    return { from: seoulDate.format(now - (days - 1) * 86400000), through: seoulDate.format(now) };
}

export function RecommendationNavigation() {
    const path = usePathname();
    return <nav aria-label="추천 관리 화면" className="flex flex-wrap gap-2 border-b border-stone-200">
        {[{ href: recommendationRoot, label: "추천 내역" }, { href: recommendationRoot + "/analytics", label: "이용 통계" }]
            .map(({ href, label }) => {
                const active = href === recommendationRoot ? path !== recommendationRoot + "/analytics" : path === href;
                return <Link key={href} href={href} aria-current={active ? "page" : undefined}
                    className={"inline-flex min-h-11 items-center border-b-2 px-3 text-sm focus-visible:outline-2 " +
                    (active ? "border-stone-800 font-semibold text-stone-900" : "border-transparent text-stone-600 hover:text-stone-900")}>
                    {label}
                </Link>;
            })}
    </nav>;
}

export function PeriodFields({ period, change }: { period: Period; change: (period: Period) => void }) {
    return <>
        <label className="grid min-w-0 gap-1">시작일 (KST)
            <input type="date" className="ui-input min-w-0" required value={period.from}
                max={period.through || recentPeriod(1).through} onChange={e => change({ ...period, from: e.target.value })} />
        </label>
        <label className="grid min-w-0 gap-1">종료일 (KST)
            <input type="date" className="ui-input min-w-0" required value={period.through}
                min={period.from} max={recentPeriod(1).through} onChange={e => change({ ...period, through: e.target.value })} />
        </label>
    </>;
}

export function ScopeField({ scope, change }: { scope: Scope; change: (scope: Scope) => void }) {
    return <label className="grid min-w-0 gap-1">계정 분류
        <select className="ui-input" value={scope} onChange={e => change(e.target.value as Scope)}>
            {Object.entries(scopes).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
    </label>;
}

export function useRecommendationQuery<T>(key: unknown[], load: (signal: AbortSignal) => Promise<T>) {
    const deny = useAdminDenied();
    return useQuery({
        queryKey: ["admin-recommendations", ...key],
        queryFn: async ({ signal }) => {
            try { return await load(signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
}

export function QueryError({ error, retry }: { error: unknown; retry: () => void }) {
    return <div className="ui-state" role="alert">
        <p>{adminMemberError(error)}</p>
        <button type="button" className="ui-button-secondary mt-3" onClick={retry}>다시 조회</button>
    </div>;
}
