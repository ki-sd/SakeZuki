"use client";

import Link from "next/link";
import { getRecommendation, recommendationRoot, scopes, statuses } from "@/app/api/adminRecommendations";
import AdminPageHeading from "./AdminPageHeading";
import { formatTime, QueryError, useRecommendationQuery } from "./RecommendationAdminUi";

const eventLabels = { RESERVE: "예약", COMMIT: "확정", REFUND: "반환" };

export default function RecommendationDetails({ id }: { id: string }) {
    const detail = useRecommendationQuery(["detail", id], signal => getRecommendation(id, signal));
    const heading = <AdminPageHeading title="추천 요청 상세" action={
        <Link className="ui-button-secondary" href={recommendationRoot + "#request-" + id}>목록으로</Link>
    } />;
    if (detail.isPending) return <>{heading}<p className="ui-state" role="status">추천 상세를 불러오고 있습니다…</p></>;
    if (detail.isError) return <>{heading}<QueryError error={detail.error} retry={() => void detail.refetch()} /></>;
    const { member, pairing, events, completedSeconds } = detail.data;
    const { request, results, selectedSake } = pairing;
    const status = statuses[request.status as keyof typeof statuses];
    const rows = [
        ["요청 식별자", request.id],
        ["요청 시각 (KST)", formatTime(request.createdAt)],
        ["처리 상태", status],
        ["완료까지 걸린 시간", completedSeconds == null ? "미기록" : completedSeconds + "초"],
        ["개인화", request.personalized == null ? "미기록" : request.personalized ? "적용" : "미적용"],
        ["확정 차감", request.charged == null ? "미기록" : request.charged + "크레딧"],
    ];

    return <>
        {heading}
        <section className="ui-panel space-y-4 p-4 sm:p-6" aria-label="요청 정보">
            <h2 className="break-words text-lg font-semibold">{request.kind === "SAKE" ? request.input ?? "음식 입력 열람 불가" :
                selectedSake?.nameKo ?? selectedSake?.nameJa ?? "사케로 음식 추천"}</h2>
            <p className="break-words text-sm">
                <Link className="underline underline-offset-4" href={"/admin/members/" + member.memberNo}>
                    {member.displayName || "회원"} #{member.memberNo}
                </Link>
                {" · "}{member.demo ? "체험 계정 · " : ""}{scopes[member.accountClass]}
                {selectedSake?.catalogExists && <>{" · "}<Link className="underline underline-offset-4"
                    href={"/admin/sakes/" + selectedSake.sakeNo}>현재 사케 정보</Link></>}
            </p>
            <dl className="grid gap-3 border-t border-stone-200 pt-4 text-sm sm:grid-cols-2">
                {rows.map(([label, value]) => <div key={label} className="min-w-0">
                    <dt className="text-stone-600">{label}</dt><dd className="break-words font-medium">{value}</dd>
                </div>)}
            </dl>
        </section>
        <section className="space-y-3" aria-labelledby="saved-recommendations">
            <h2 id="saved-recommendations" className="text-lg font-semibold">추천 당시의 결과</h2>
            {!request.snapshotAvailable ? <p className="ui-state">저장된 추천 결과가 없거나 열람 기간이 지났습니다.</p> :
                results.length === 0 ? <p className="ui-state">저장된 결과에 표시할 항목이 없습니다.</p> :
                    <ol className="ui-panel divide-y divide-stone-200">
                        {results.map((item, index) => <li key={index} className="space-y-1 break-words p-4">
                            <h3 className="font-semibold">{index + 1}위 · {item.nameKo ?? item.nameJa ?? "이름 미기록"}</h3>
                            <p className="text-sm text-stone-700">{[item.nameKo ? item.nameJa : null, item.brewery].filter(Boolean).join(" · ")}</p>
                            {item.reason && <p className="text-sm leading-relaxed">{item.reason}</p>}
                            {item.sakeNo != null && (item.catalogExists ?
                                <Link className="text-sm underline underline-offset-4" href={"/admin/sakes/" + item.sakeNo}>현재 사케 정보</Link> :
                                <p className="text-sm text-stone-600">현재 카탈로그에서 찾을 수 없습니다.</p>)}
                        </li>)}
                    </ol>}
        </section>
        <section className="space-y-3" aria-labelledby="request-credit">
            <h2 id="request-credit" className="text-lg font-semibold">크레딧 처리 내역</h2>
            {events.length === 0 ? <p className="ui-state">이 요청에 연결된 크레딧 원장 기록이 없습니다.</p> :
                <ul className="ui-panel divide-y divide-stone-200">
                    {events.map(event => <li key={event.kind} className="flex flex-wrap justify-between gap-2 p-4 text-sm">
                        <span>{eventLabels[event.kind]}{event.kind !== "COMMIT" && " · " + event.quantity + "크레딧"}</span>
                        <span className="text-stone-600">{formatTime(event.occurredAt)}</span>
                    </li>)}
                </ul>}
        </section>
    </>;
}
