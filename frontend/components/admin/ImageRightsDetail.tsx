"use client";

import Link from "next/link";
import { useParams, useSearchParams } from "next/navigation";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { readImageRights, rightsRoot, root } from "@/app/api/adminSakes";
import { statusCode } from "@/app/api/admin-review";
import { useAdminDenied } from "./AdminBoundary";
import AdminPageHeading from "./AdminPageHeading";
import ImageRightsPanel from "./ImageRightsPanel";
import { RightsSummary, SakeLabel } from "./SakeDirectory";

const decisions: Record<string, string> = {
    GRANTED: "이용 허가", DENIED: "이용 불허", REVOKED: "권리 철회", STOPPED: "공개 중단", REMOVED: "대표 이미지 제거",
};
const scopes: Record<string, string> = { PUBLIC_WEB: "웹 공개", INTERNAL: "내부 사용", PRODUCT: "이 상품", ROOT: "원천과 파생본" };
const reasons: Record<string, string> = { RIGHTS: "이용 권리", PRIVACY: "개인정보 노출", REPORT: "신고 접수" };
const stamp = new Intl.DateTimeFormat("ko-KR", { dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Seoul" });
const displayTime = (value: string) => stamp.format(new Date(value + "Z"));

export default function ImageRightsDetail() {
    const { id } = useParams<{ id: string }>();
    const params = useSearchParams();
    const deny = useAdminDenied();
    const cache = useQueryClient();
    const result = useQuery({
        queryKey: ["admin-image-rights-detail", id],
        queryFn: async ({ signal }) => {
            try { return await readImageRights(id, signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const returnTo = rightsRoot + (params.size ? "?" + params : "") + "#sake-" + id;
    const productParams = new URLSearchParams({ rightsQuery: params.toString() });
    const product = root + "/" + id;
    return <>
        <AdminPageHeading title="이미지 공개 권리 상세"
            action={<Link className="ui-button-secondary" href={returnTo}>권리 목록</Link>} />
        {result.isPending && <p role="status">권리 상태를 조회하고 있습니다…</p>}
        {result.isError && <p className="ui-state" role="alert">
            {statusCode(result.error) === 404 ? "상품을 찾을 수 없습니다." : "권리 상태를 불러오지 못했습니다."}
            <button type="button" className="ml-3 underline" onClick={() => void result.refetch()}>다시 조회</button>
        </p>}
        {result.data && <>
            <section aria-label="상품과 공개 상태" className="ui-panel grid gap-4 p-4 sm:grid-cols-[minmax(0,1fr)_auto]">
                <SakeLabel item={result.data.item} />
                <div className="space-y-2 sm:text-right">
                    <RightsSummary item={result.data.item} />
                    {result.data.sourceHost && <p className="break-all text-sm text-stone-600">출처 도메인 · {result.data.sourceHost}</p>}
                    <div className="flex flex-wrap gap-2">
                        <Link className="ui-button-secondary" href={product + "?" + productParams}>사케 상세</Link>
                        <Link className="ui-button-secondary" href={product + "/edit?tab=image&" + productParams}>사케 수정</Link>
                    </div>
                </div>
            </section>
            <section className="ui-panel space-y-3 p-4">
                <h2 className="font-semibold">권리 변경 이력</h2>
                {result.data.events.length === 0 ? <p className="text-sm text-stone-600">기록된 권리 이력이 없습니다.</p> :
                    <ol className="divide-y divide-stone-200">
                        {result.data.events.map((event, index) => <li key={event.occurredAt + "-" + index} className="space-y-1 py-3 text-sm">
                            <div className="flex flex-wrap items-baseline justify-between gap-x-3">
                                <p className="font-medium">{decisions[event.decision] ?? "권리 판단"}{scopes[event.scope] && " · " + scopes[event.scope]}</p>
                                <time className="text-stone-600" dateTime={event.occurredAt + "Z"}>{displayTime(event.occurredAt)}</time>
                            </div>
                            {event.reason && reasons[event.reason] && <p>중단 사유 · {reasons[event.reason]}</p>}
                            {event.scope === "PUBLIC_WEB" && <p>{event.policy && "정책 " + event.policy + " · "}
                                {event.hasEvidence ? "권리 증빙 기록 있음" : "권리 증빙 기록 없음"}</p>}
                            {event.validFrom && <p>유효 기간 {displayTime(event.validFrom)} ~ {event.validUntil ? displayTime(event.validUntil) : "종료 일시 미등록"}</p>}
                        </li>)}
                    </ol>}
            </section>
            <ImageRightsPanel initialSakeNo={result.data.item.no} onStopped={async () => {
                await Promise.all([result.refetch(), cache.invalidateQueries({ queryKey: ["admin-image-rights"] }),
                    cache.invalidateQueries({ queryKey: ["admin-sakes"] }), cache.invalidateQueries({ queryKey: ["admin-sake-image", result.data.item.no] })]);
            }} />
        </>}
    </>;
}
