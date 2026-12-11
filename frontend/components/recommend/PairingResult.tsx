import Link from "next/link";
import SakeImage from "@/components/sake/SakeImage";
import { getSakeTypeLabel } from "@/commons/sake";
import type { PairingView, CatalogProduct } from "@/types/pairing";

export default function PairingResult({ result }: { result: PairingView }) {
    // 공개 편집 예시와 개인 스냅샷은 표시만 공유한다. 이 컴포넌트에는 조회·과금 동작을 넣지 않는다.
    const selected = result.selectedSake;
    return <section aria-label="추천 결과" className="space-y-5">
        <h2 className="break-words text-2xl font-semibold tracking-tight [overflow-wrap:anywhere]">{result.inputLabel}</h2>
        {result.personalized && <p className="break-keep text-sm text-stone-600">추천 순서에 저장한 맛 취향을 반영했어요.</p>}
        {selected && <section className="ui-panel flex gap-4 p-5" aria-label="선택한 사케">
            <div className="relative h-24 w-16 shrink-0 rounded bg-stone-50">
                <SakeImage src={selected.imageUrl ?? null} alt={selected.nameKo || selected.nameJa} />
            </div>
            <div className="min-w-0 flex-1 space-y-3">
                <p className="text-xs text-stone-500">{getSakeTypeLabel(selected.sakeType)}</p>
                <ProductFacts product={selected} />
                <Link className="inline-block text-sm underline underline-offset-4" href={`/sake/${selected.no}`}>선택한 사케 자세히 보기</Link>
            </div>
        </section>}
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
            {result.sakes.map(sake => <article key={sake.no} className="ui-panel min-w-0 overflow-hidden">
                <div className="relative h-44 bg-stone-50 p-4"><SakeImage src={sake.imageUrl ?? null} alt={sake.nameKo || sake.nameJa} /></div>
                <div className="space-y-3 p-5"><p className="text-xs text-stone-500">{getSakeTypeLabel(sake.sakeType)}</p>
                    <h3 className="break-words font-semibold leading-relaxed"><Link href={`/sake/${sake.no}`} className="underline-offset-4 hover:underline">{sake.nameKo || sake.nameJa}</Link></h3>
                    {sake.nameKo && <p lang="ja" className="break-words text-xs text-stone-500">{sake.nameJa}</p>}
                    <ProductFacts product={sake} />
                    <p className="break-words text-sm leading-7 text-stone-600 [overflow-wrap:anywhere]">{sake.reason}</p>
                    <Link className="inline-block text-sm font-medium underline underline-offset-4" href={`/sake/${sake.no}`}>사케 자세히 보기</Link>
                </div>
            </article>)}
            {result.foods.map((food, index) => <article key={`${food.name}-${index}`} className="ui-panel min-w-0 break-words p-6 [overflow-wrap:anywhere]">
                <h3 className="text-lg font-semibold">{food.name}</h3>
                <p className="mt-3 text-sm leading-7 text-stone-600">{food.reason}</p>
            </article>)}
        </div>
        {result.sakes.length === 0 && result.foods.length === 0 && <p className="ui-state">표시할 추천 결과가 없습니다.</p>}
    </section>;
}

export function ProductFacts({ product }: { product: Pick<CatalogProduct, "breweryNameKo" | "prefecture" | "polishingRatio" | "alcoholPercentage" | "sakeMeterValue"> }) {
    // 과거 기록에서는 당시 스냅샷의 수치를 사용한다. 현재 DB를 재조회해 결과를 바꾸지 않는다.
    const facts = [["양조장", product.breweryNameKo], ["지역", product.prefecture], ["정미보합", product.polishingRatio], ["알코올", product.alcoholPercentage], ["니혼슈도", product.sakeMeterValue]].filter(([, value]) => value);
    return facts.length ? <dl className="grid grid-cols-2 gap-x-4 gap-y-2 text-xs leading-6">{facts.map(([label, value]) => <div key={label}><dt className="text-stone-500">{label}</dt><dd className="break-words text-stone-700">{value}</dd></div>)}</dl> : null;
}
