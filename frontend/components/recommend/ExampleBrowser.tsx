"use client";

import { useState } from "react";
import { useQueries, useQuery } from "@tanstack/react-query";
import { getExampleImage, getExamples } from "@/app/api/examples";
import PairingResult from "./PairingResult";
import type { PairingProduct, PublicExample } from "@/types/pairing";

export default function ExampleBrowser() {
    const query = useQuery({ queryKey: ["public-pairing-examples"], queryFn: getExamples, retry: false, staleTime: 300000 });
    const [slug, setSlug] = useState<string | null>(null);
    if (query.isPending) return <p role="status" className="ui-state">추천 예시를 불러오는 중…</p>;
    if (query.isError) return <div role="status" className="ui-state"><p>추천 예시를 불러오지 못했습니다.</p>
        <button className="ui-button-secondary mt-4" onClick={() => query.refetch()}>예시 다시 불러오기</button></div>;
    if (!query.data?.length) return <p className="ui-state">아직 등록된 추천 예시가 없습니다.</p>;
    const examples = query.data;
    const selected = examples.find(item => item.slug === slug) ?? examples[0];
    return <div className="space-y-6">
        <div className="flex flex-wrap gap-2" aria-label="추천 예시 선택">{examples.map(item => <button key={item.slug} type="button" aria-pressed={selected.slug === item.slug}
            onClick={() => setSlug(item.slug)} className={`min-h-11 rounded-full border px-4 py-2 text-sm transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-stone-700 ${selected.slug === item.slug ? "border-stone-800 bg-stone-800 text-white" : "border-stone-300 bg-white text-stone-700 hover:bg-stone-100"}`}>
            {item.title}</button>)}</div>
        <p className="text-sm leading-6 text-stone-600">{selected.sourceNote}</p>
        <ExampleResult example={selected} />
    </div>;
}

function ExampleResult({ example }: { example: PublicExample }) {
    const products = example.selectedSake ? [example.selectedSake, ...example.sakes] : example.sakes;
    const ids = [...new Set(products.map(product => product.no))];
    const images = useQueries({
        queries: ids.map(no => ({
            queryKey: ["public-example-image", no],
            queryFn: () => getExampleImage(no),
            retry: false,
            staleTime: 300000,
        })),
    });
    const withImage = (product: PairingProduct) => ({
        ...product, imageUrl: images[ids.indexOf(product.no)]?.data ?? null,
    });
    return <PairingResult result={{
        ...example,
        sakes: example.sakes.map(withImage),
        selectedSake: example.selectedSake ? withImage(example.selectedSake) : null,
    }} />;
}
