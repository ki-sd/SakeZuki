import type { Metadata } from "next";
import Link from "next/link";
import Header from "@/components/layout/Header";
import ExampleBrowser from "@/components/recommend/ExampleBrowser";

export const metadata: Metadata = { title: "추천 예시 | SakeZuki", description: "음식에 어울리는 사케와 사케에 어울리는 음식을 살펴보세요. 로그인 없이 볼 수 있습니다." };
export default function ExamplesPage() {
    return <><Header /><main id="main-content" className="page-shell space-y-7 py-8 sm:py-12">
        <h1 className="text-3xl font-semibold tracking-tight sm:text-4xl">추천 예시</h1>
        <ExampleBrowser />
        <nav aria-label="추천 예시 관련 메뉴" className="flex flex-wrap gap-3 border-t border-stone-200 pt-5">
            <Link className="ui-button" href="/sake">사케 탐색하기</Link><Link className="ui-button-secondary" href="/account">마이페이지</Link>
        </nav>
    </main></>;
}
