"use client";

import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { imageSources, listImageRights, listSakes, rightsRoot, rightsStates, root, type Item, type RightsItem } from "@/app/api/adminSakes";
import AdminPageHeading from "./AdminPageHeading";
import { useAdminDenied } from "./AdminBoundary";
import { getPrefectureLabel, getSakeTypeLabel } from "@/commons/sake";
import SakeImage from "@/components/sake/SakeImage";

export function SakeLabel({ item }: { item: Item }) {
    return <div className="flex min-w-0 items-center gap-3 [overflow-wrap:anywhere]">
        <div className="relative h-20 w-14 shrink-0 overflow-hidden rounded bg-stone-50">
            <SakeImage src={item.imageUrl} alt={item.imageUrl ? item.nameKo || item.nameJa : "대표 이미지 미표시"} />
        </div>
        <div className="min-w-0 space-y-1">
            <p className="font-semibold">{item.nameKo || "한국어 이름 없음"}</p>
            <p lang="ja" className="text-sm text-stone-600">{item.nameJa}</p>
            <p className="text-sm">{item.breweryKo || item.breweryJa} · {getPrefectureLabel(item.prefecture)}</p>
            <p className="text-xs text-stone-600">#{item.no} · {getSakeTypeLabel(item.sakeType)}</p>
        </div>
    </div>;
}

export function RightsSummary({ item }: { item: RightsItem }) {
    return <div className="text-sm">
        <p className={item.publicState === "STOPPED" ? "font-medium text-red-700" : "font-medium"}>{rightsStates[item.publicState]}</p>
        <p className="text-stone-600">{imageSources[item.sourceType]}</p>
    </div>;
}

export default function SakeDirectory({ rights = false }: { rights?: boolean }) {
    const router = useRouter();
    const params = useSearchParams();
    const deny = useAdminDenied();
    const query = params.toString();
    const directory = rights ? rightsRoot : root;
    const result = useQuery({
        queryKey: [rights ? "admin-image-rights" : "admin-sakes", query], placeholderData: keepPreviousData,
        queryFn: async ({ signal }) => {
            try {
                const filters = new URLSearchParams(query);
                return rights ? await listImageRights(filters, signal) : await listSakes(filters, signal);
            }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    const data = result.data;
    const filters = [
        { key: "region", label: "지역", options: data?.regions, text: getPrefectureLabel },
        ...(rights ? [
            { key: "state", label: "공개 권리 상태", options: Object.keys(rightsStates), text: (v: string) => rightsStates[v as keyof typeof rightsStates] },
            { key: "source", label: "이미지 출처", options: Object.keys(imageSources), text: (v: string) => imageSources[v as keyof typeof imageSources] },
        ] : [{ key: "type", label: "등급", options: data && "types" in data ? data.types : undefined, text: getSakeTypeLabel }]),
        { key: "image", label: "대표 이미지 표시", options: ["true", "false"], text: (v: string) => v === "true" ? "있음" : "없음" },
    ];
    function page(next?: number) {
        const url = new URLSearchParams(query);
        if (next) url.set("after", String(next)); else url.delete("after");
        return directory + "?" + url;
    }
    return <>
        <AdminPageHeading title={rights ? "이미지 공개 권리" : "사케 관리"}
            description={rights ? "상품을 찾아 현재 공개 상태와 권리 이력을 확인하세요." : undefined}
            action={!rights && <Link href={root + "/new?" + query} className="ui-button">신규 등록</Link>} />
        <form key={query} className={"ui-panel grid grid-cols-2 gap-3 p-4 text-sm sm:grid-cols-3" + (rights ? " lg:grid-cols-4" : "")} onSubmit={event => {
            event.preventDefault();
            const filters = new URLSearchParams();
            new FormData(event.currentTarget).forEach((value, key) => {
                if (typeof value === "string" && value.trim()) filters.set(key, key === "q" ? value.trim() : value);
            });
            router.push(directory + "?" + filters);
        }}>
            <label className="grid min-w-0 gap-1 col-span-full">상품명 또는 양조장
                <input className="ui-input" name="q" maxLength={100} placeholder="한국어·일본어 상품명, 양조장, 상품번호" defaultValue={params.get("q") ?? ""} />
            </label>
            {filters.map(({ key, label, options, text }) =>
                <label key={key} className="grid min-w-0 gap-1">{label}
                    <select className="ui-input" name={key} key={String(!!options)} defaultValue={params.get(key) ?? ""}>
                        <option value="">전체</option>
                        {options?.map(value => <option key={value} value={value}>{text(value)}</option>)}
                    </select>
                </label>)}
            <div className="flex items-center justify-end gap-5 col-span-full">
                <button type="button" className="h-11 underline" onClick={event => {
                    event.currentTarget.form?.reset();
                    router.push(directory);
                }}>초기화</button>
                <button className="ui-button" disabled={result.isFetching}>검색</button>
            </div>
        </form>
        {result.isFetching && <p role="status">상품을 조회하고 있습니다…</p>}
        {result.isError && <p className="ui-state" role="alert">목록을 불러오지 못했습니다. <button className="underline"
            onClick={() => void result.refetch()}>다시 조회</button></p>}
        {data && !result.isPlaceholderData && !result.isError && <>
            {data.items.length ? <ul className="ui-panel divide-y divide-stone-200 px-4" aria-label="사케 목록">
                {data.items.map(item => <li key={item.no} id={`sake-${item.no}`} className="grid scroll-mt-4 items-center gap-2 py-3 sm:grid-cols-[minmax(0,1fr)_auto]">
                    <SakeLabel item={item} />
                    <div className="flex flex-wrap items-center justify-between gap-3 sm:justify-end">
                        {rights && "publicState" in item ? <>
                            <RightsSummary item={item as RightsItem} />
                            <Link className="ui-button-secondary" href={directory + "/" + item.no + "?" + query}>권리 상세</Link>
                        </> : <>
                            <Link className="ui-button-secondary" href={root + "/" + item.no + "?" + query}>상세</Link>
                            <Link className="ui-button-secondary" href={root + "/" + item.no + "/edit?" + query}>수정</Link>
                        </>}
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
