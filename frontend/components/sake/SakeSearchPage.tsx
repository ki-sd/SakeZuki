import type {Metadata} from "next";
import {Suspense} from "react";
import Header from "@/components/layout/Header";
import SakeSearch from "@/components/sake/SakeSearch";

export const sakeSearchMetadata: Metadata = {
    title: "사케 찾기 | SakeZuki",
    description: "사케 이름을 검색하거나 종류별로 찾아보세요. 사케 상세 정보와 양조장을 확인할 수 있습니다.",
};

export default function SakeSearchPage() {
    return (
        <>
            <link rel="canonical" href="/" />
            <Header />
            <main id="main-content" className="pb-16">
                <Suspense fallback={<p role="status" className="page-shell py-8">사케 목록 불러오는 중</p>}>
                    <SakeSearch />
                </Suspense>
            </main>
        </>
    );
}
