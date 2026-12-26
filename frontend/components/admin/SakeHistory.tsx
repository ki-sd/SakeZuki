"use client";

import Link from "next/link";
import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { readHistory } from "@/app/api/adminSakes";
import { useAdminDenied } from "./AdminBoundary";

const origins = {
    ADMIN_CREATE: "관리자 직접 등록",
    ADMIN_EDIT: "관리자 직접 수정",
    ADMIN_IMAGE: "관리자 대표 이미지 변경",
    SUBMISSION_APPROVAL: "제보 승인 등록",
};
const time = new Intl.DateTimeFormat("ko-KR", {
    timeZone: "Asia/Seoul", dateStyle: "medium", timeStyle: "medium",
});
function display(value: string | number | null) {
    if (value === null) return "미등록";
    return value === "" ? '빈 문자열 ("")' : String(value);
}

export default function SakeHistory({ sakeNo, labels }: { sakeNo: number; labels: Record<string, string> }) {
    const [cursors, setCursors] = useState<number[]>([]);
    const deny = useAdminDenied();
    const before = cursors.at(-1);
    const result = useQuery({
        queryKey: ["admin-sake-history", sakeNo, before],
        queryFn: async ({ signal }) => {
            try { return await readHistory(sakeNo, before, signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const next = result.data?.next;
    return <section aria-labelledby="sake-history" className="ui-panel space-y-4 p-5">
        <h2 id="sake-history" className="font-semibold">변경 이력</h2>
        {result.isPending && <p role="status">이력을 조회하고 있습니다…</p>}
        {result.isError && <p role="alert">이력을 불러오지 못했습니다.
            <button className="ml-3 underline" onClick={() => void result.refetch()}>다시 조회</button>
        </p>}
        {result.data?.entries.length === 0 && <p>기록된 변경 이력이 없습니다.</p>}
        <ol className="divide-y divide-stone-200">
            {result.data?.entries.map(entry => <li key={entry.id} className="space-y-3 py-4">
                <div className="flex flex-wrap justify-between gap-2 text-sm">
                    <strong>{origins[entry.origin]}</strong>
                    <time dateTime={entry.occurredAt + "Z"}>{time.format(new Date(entry.occurredAt + "Z"))}</time>
                </div>
                <p className="text-sm text-stone-600">{entry.actorNo === null ? "변경 주체 확인 불가" : "관리자 #" + entry.actorNo}</p>
                {entry.submissionId && <Link className="text-sm underline" href={"/admin/submissions/" + encodeURIComponent(entry.submissionId)}>관련 제보 보기</Link>}
                <dl className="space-y-2 text-sm">
                    {Object.entries(entry.changes).map(([field, change]) => <div key={field} className="min-w-0 break-words">
                        <dt className="font-medium">{labels[field] || field}</dt>
                        <dd className="grid gap-1 sm:grid-cols-2">
                            <span className="break-all">변경 전 · {display(change.before)}</span>
                            <span className="break-all">변경 후 · {display(change.after)}</span>
                        </dd>
                    </div>)}
                </dl>
            </li>)}
        </ol>
        {(cursors.length > 0 || next != null) && <div className="flex flex-wrap gap-2">
            {cursors.length > 0 && <button className="ui-button-secondary" onClick={() => setCursors(cursors.slice(0, -1))}>최근 이력</button>}
            {next != null && <button className="ui-button-secondary" onClick={() => setCursors([...cursors, next])}>이전 이력</button>}
        </div>}
    </section>;
}
