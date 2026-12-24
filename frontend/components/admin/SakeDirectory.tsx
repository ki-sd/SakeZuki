"use client";

import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { listSakes, root, type Item } from "@/app/api/adminSakes";
import { useAdminDenied } from "./AdminBoundary";
import { getPrefectureLabel, getSakeTypeLabel } from "@/commons/sake";
import SakeImage from "@/components/sake/SakeImage";

export function SakeLabel({ item }: { item: Item }) {
    return <div className="flex min-w-0 items-center gap-4 break-words">
        <div className="relative flex h-24 w-16 shrink-0 items-center justify-center rounded bg-stone-50 text-center text-xs text-stone-500">
            {item.imageUrl ? <SakeImage src={item.imageUrl} alt={item.nameKo || item.nameJa} /> : "이미지 없음"}
        </div>
        <div className="min-w-0 space-y-1">
            <p className="text-xs text-stone-500">#{item.no} · {getSakeTypeLabel(item.sakeType)}</p>
            <p className="font-semibold">{item.nameKo || "한국어 이름 없음"}</p>
            <p lang="ja" className="text-sm text-stone-600">{item.nameJa}</p>
            <p className="text-sm">{item.breweryKo || item.breweryJa} · {getPrefectureLabel(item.prefecture)}</p>
        </div>
    </div>;
}

export default function SakeDirectory() {
    const router = useRouter();
    const params = useSearchParams();
    const deny = useAdminDenied();
    const query = params.toString();
    const result = useQuery({
        queryKey: ["admin-sakes", query], placeholderData: keepPreviousData,
        queryFn: async ({ signal }) => {
            try { return await listSakes(new URLSearchParams(query), signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const data = result.data;
    function page(next?: number) {
        const url = new URLSearchParams(query);
        if (next) url.set("after", String(next)); else url.delete("after");
        return root + "?" + url;
    }
    return <>
        <div className="flex flex-wrap items-center justify-between gap-3">
            <h1 className="text-2xl font-semibold">사케 관리</h1>
            <Link href={root + "/new?" + query} className="ui-button">신규 등록</Link>
        </div>
        <form key={query} className="ui-panel grid gap-3 p-4 text-sm sm:grid-cols-3" onSubmit={event => {
            event.preventDefault();
            const filters = new URLSearchParams();
            new FormData(event.currentTarget).forEach((value, key) => {
                if (typeof value === "string" && value.trim()) filters.set(key, key === "q" ? value.trim() : value);
            });
            router.push(root + "?" + filters);
        }}>
            <label className="grid min-w-0 gap-1 sm:col-span-3">상품명 또는 양조장
                <input className="ui-input" name="q" maxLength={100} placeholder="한국어 또는 일본어" defaultValue={params.get("q") ?? ""} />
            </label>
            {([["region", "지역", data?.regions], ["type", "등급", data?.types],
                ["image", "이미지", ["true", "false"]]] as const).map(([key, label, options]) =>
                <label key={key} className="grid min-w-0 gap-1">{label}
                    <select className="ui-input" name={key} key={String(!!options)} defaultValue={params.get(key) ?? ""}>
                        <option value="">전체</option>
                        {options?.map(value => <option key={value} value={value}>
                            {key === "image" ? value === "true" ? "있음" : "없음" : key === "region" ? getPrefectureLabel(value) : getSakeTypeLabel(value)}
                        </option>)}
                    </select>
                </label>)}
            <div className="flex items-center justify-end gap-5 sm:col-span-3">
                <button type="button" className="h-11 underline" onClick={event => {
                    event.currentTarget.form?.reset();
                    router.push(root);
                }}>초기화</button>
                <button className="ui-button" disabled={result.isFetching}>검색</button>
            </div>
        </form>
        {result.isFetching && <p role="status">상품을 조회하고 있습니다…</p>}
        {result.isError && <p className="ui-state" role="alert">목록을 불러오지 못했습니다. <button className="underline"
            onClick={() => void result.refetch()}>다시 조회</button></p>}
        {data && !result.isPlaceholderData && !result.isError && <>
            {data.items.length ? <ul className="ui-panel divide-y divide-stone-200 px-4" aria-label="사케 목록">
                {data.items.map(item => <li key={item.no} className="flex flex-wrap items-center justify-between gap-3 py-4 sm:flex-nowrap">
                    <SakeLabel item={item} />
                    <div className="ml-auto flex shrink-0 gap-2">
                        <Link className="ui-button-secondary" href={root + "/" + item.no + "?" + query}>상세</Link>
                        <Link className="ui-button-secondary" href={root + "/" + item.no + "/edit?" + query}>수정</Link>
                    </div>
                </li>)}
            </ul> : <p className="ui-state">조건에 맞는 상품이 없습니다.</p>}
            <div className="flex justify-center gap-3">
                {params.has("after") && <Link className="ui-button-secondary" href={page()}>첫 페이지</Link>}
                {data.next && <Link className="ui-button-secondary" href={page(data.next)}>다음 페이지</Link>}
            </div>
        </>}
    </>;
}
