"use client";

import Link from "next/link";
import {useQuery} from "@tanstack/react-query";
import {getSakeList} from "@/app/api/sake";
import SakeCard from "@/components/sake/SakeCard";
import {useSearchParams} from "next/navigation";
import {type SubmitEvent,useState} from "react";
import {SAKE_TYPES} from "@/commons/sake";

// 목록 API의 조건을 브라우저 URL에도 저장한다. 나머지 매개변수와 현재 경로는 유지한다.
function updateSearch(changes: Record<string, string | null>) {
    const url = new URL(window.location.href);
    for (const [name, value] of Object.entries(changes)) {
        if (value) url.searchParams.set(name, value);
        else url.searchParams.delete(name);
    }
    if (url.href !== window.location.href) window.history.pushState(null, "", url);
}

export default function SakeSearch(){
    const params = useSearchParams();
    const searchKeyword = params.get("fd") ?? "";
    const requestedType = params.get("sakeType") ?? "";
    const sakeType = SAKE_TYPES.some(type => type.value !== "非公開" && type.value === requestedType)
        ? requestedType
        : "";
    const rawPage = params.get("page") ?? "";
    const requestedPage = Number(rawPage);
    // 목록 API는 페이지당 12건을 기준으로 Java int OFFSET을 계산한다.
    const maxPage = Math.floor(2147483647 / 12);
    const page = /^[1-9]\d*$/.test(rawPage) && requestedPage <= maxPage
        ? requestedPage
        : 1;

    // 입력 중에는 요청하지 않는다. 제출하거나 브라우저 이력에서 검색어를 복원하면 입력값도 동기화한다.
    const [draft, setDraft] = useState({submitted: searchKeyword, value: searchKeyword});
    if (draft.submitted !== searchKeyword) {
        setDraft({submitted: searchKeyword, value: searchKeyword});
    }
    // queryKey의 페이지·검색어·종류 조합이 캐시를 구분한다. 값이 바뀌면 새 조건의 queryFn이 실행된다.
    // placeholderData는 페이지 이동 중 직전 결과를 잠시 유지하고, isFetching으로 재조회 중임을 표시한다.
    // 사케 목록 조회
    const {data,isLoading,isError,isFetching}=useQuery({
        queryKey:["sakeList",page,searchKeyword,sakeType],
        queryFn:()=>getSakeList(page,searchKeyword,sakeType),
        placeholderData:(previousData)=>previousData,
        retry:false
    });
    const handleSearch = (event: SubmitEvent<HTMLFormElement>) => {
        event.preventDefault();
        const keyword = draft.value.trim();
        setDraft({submitted: searchKeyword, value: keyword});
        updateSearch({fd: keyword, page: null});
    };

    const setPage = (nextPage: number) => updateSearch({page: nextPage === 1 ? null : String(nextPage)});

    return (
        <>
            {/* 목록 상단 검색 영역 */}
            <section className={"border-b border-stone-200 bg-white"}>
                <div className={"page-shell py-8 sm:py-10"}>
                    <h1 className={"text-2xl font-semibold tracking-tight text-stone-900"}>
                        사케 찾기
                    </h1>

                    <p className={"mt-1.5 text-sm text-stone-500"}>
                        이름을 검색하거나 종류로 살펴보세요.
                    </p>

                    <form onSubmit={handleSearch} className={"mt-6 flex max-w-2xl gap-2"}>
                        <input type="text" value={draft.value} aria-label={"사케 이름 검색"}
                               onChange={(event)=>setDraft({submitted: searchKeyword, value: event.target.value})}
                               placeholder="사케 이름을 입력하세요"
                               className={"ui-input flex-1"}/>

                        <button type="submit"
                                className={"ui-button"}>
                            검색
                        </button>
                    </form>

                    {/* 사케 종류 필터 */}
                    <div className={"mt-5 flex flex-wrap gap-1.5"} aria-label={"사케 종류 필터"}>
                        {/* 고정된 종류 값은 key로 쓰고, 선택값이 바뀌면 React가 버튼 강조를 다시 그린다. */}
                        {SAKE_TYPES.filter((type)=>type.value!=="非公開").map((type)=>(
                            <button key={type.value} type="button" onClick={()=>updateSearch({sakeType: type.value, page: null})} aria-pressed={sakeType===type.value}
                                    className={`cursor-pointer rounded-md border px-3 py-1.5 text-xs font-medium transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-stone-700 ${
                                        sakeType===type.value
                                            ? "border-stone-800 bg-stone-800 text-white"
                                            : "border-stone-200 bg-white text-stone-600 hover:border-stone-500 hover:text-stone-900"
                                    }`}>
                                {type.label}
                            </button>
                        ))}
                    </div>
                </div>
            </section>

            {/* 사케 목록 */}
            <section className={"page-shell py-8 sm:py-10"}>
                <div className={"mb-5 flex items-end justify-between gap-3"}>
                    <h2 className={"text-lg font-semibold text-stone-900"}>
                        사케 목록
                    </h2>

                    <div className="flex flex-wrap items-center justify-end gap-x-4 gap-y-2 text-sm">
                        {data && <p className="tabular-nums text-stone-500">총 {data.count.toLocaleString()}개</p>}
                        <Link href="/account/submissions/new" className="underline underline-offset-4">사케 제보하기</Link>
                    </div>
                </div>

                {/* 최초 로딩과 재조회는 다르다. 직전 데이터가 없을 때만 스켈레톤을 보여준다. */}
                {isLoading && (
                    <div className={"grid grid-cols-2 gap-3 sm:grid-cols-3 sm:gap-5 lg:grid-cols-4"} aria-label={"사케 목록 불러오는 중"}>
                        {Array.from({length:8},(_,index)=>(
                            <div key={index} className={"ui-panel animate-pulse overflow-hidden"}>
                                <div className={"aspect-4/5 bg-stone-100"}/>
                                <div className={"space-y-2 p-4"}><div className={"h-4 w-3/4 rounded bg-stone-100"}/><div className={"h-3 w-1/2 rounded bg-stone-100"}/></div>
                            </div>
                        ))}
                    </div>
                )}

                {isError && (
                    <div className={"ui-state"}>
                        목록을 불러오지 못했습니다.
                    </div>
                )}

                {data && data.list.length===0 && (
                    <div className={"ui-state"}>
                        검색 결과가 없습니다.
                    </div>
                )}

                {data && data.list.length>0 && (
                    <>
                        {/* 조회된 사케 출력 */}
                        <div className={`grid grid-cols-2 gap-3 sm:grid-cols-3 sm:gap-5 lg:grid-cols-4 ${isFetching ? "opacity-60" : ""}`} aria-busy={isFetching}>
                            {/* DB 식별자 no를 key로 사용해 목록 재조회 시 같은 제품의 위치를 추적한다. */}
                            {data.list.map((sake)=>(
                                <SakeCard key={sake.no} sake={sake}/>
                            ))}
                        </div>

                        {/* 페이지네이션 */}
                        <div className={"mt-9 flex flex-wrap items-center justify-center gap-1"}>
                            <button type="button" onClick={()=>setPage(data.startPage-1)} disabled={data.startPage===1}
                                className={"cursor-pointer rounded-md px-3 py-2 text-sm text-stone-600 transition hover:bg-stone-100 focus-visible:outline-2 focus-visible:outline-stone-700 disabled:cursor-not-allowed disabled:text-stone-300"}>
                                이전
                            </button>

                            {Array.from(
                                {length:data.endPage-data.startPage+1},
                                (_,index)=>data.startPage+index
                            ).map((pageNumber)=>(
                                <button key={pageNumber} type="button" onClick={()=>setPage(pageNumber)} aria-current={page===pageNumber ? "page" : undefined}
                                    className={`h-9 min-w-9 cursor-pointer rounded-md px-2 text-sm tabular-nums transition focus-visible:outline-2 focus-visible:outline-stone-700 ${
                                        page===pageNumber
                                            ? "bg-stone-800 font-medium text-white"
                                            : "text-stone-600 hover:bg-stone-100"
                                    }`}>
                                    {pageNumber}
                                </button>
                            ))}

                            <button type="button" onClick={()=>setPage(data.endPage+1)} disabled={data.endPage===data.totalpage}
                                className={"cursor-pointer rounded-md px-3 py-2 text-sm text-stone-600 transition hover:bg-stone-100 focus-visible:outline-2 focus-visible:outline-stone-700 disabled:cursor-not-allowed disabled:text-stone-300"}>
                                다음
                            </button>
                        </div>
                    </>
                )}
            </section>
        </>
    )
}
