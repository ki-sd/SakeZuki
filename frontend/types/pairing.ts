import type { FoodRecommendResponse, SakeRecommendResponse, RecommendedFood } from "./recommend";
import type { SakeDetailResponse } from "./sake";

export type CatalogProduct = { no: number; nameKo: string | null; nameJa: string; sakeType: string | null; imageUrl?: string | null;
    breweryNameKo?: string | null; prefecture?: string | null; polishingRatio?: string | null; alcoholPercentage?: string | null; sakeMeterValue?: string | null };
export type PairingProduct = CatalogProduct & { reason: string };
export type PairingView = { kind: "SAKE" | "FOOD"; inputLabel: string; sakes: PairingProduct[]; foods: RecommendedFood[]; selectedSake?: CatalogProduct | null; personalized?: boolean };
export type PublicExample = PairingView & { slug: string; title: string; sourceType: "EDITORIAL_SAMPLE"; sourceNote: string };
export type Snapshot = SakeRecommendResponse | (FoodRecommendResponse & { sake?: SakeDetailResponse });
export type RecommendationInput = { kind: "SAKE"; food: string } | { kind: "FOOD"; sakeNo: number };

export function catalogProduct(sake: SakeDetailResponse): CatalogProduct {
    return { no: sake.no, nameKo: sake.nameKo, nameJa: sake.nameJa, sakeType: sake.sakeType, imageUrl: sake.imageUrl,
        breweryNameKo: sake.brewery?.nameKo, prefecture: sake.brewery?.prefecture, polishingRatio: sake.polishingRatio,
        alcoholPercentage: sake.alcoholPercentage, sakeMeterValue: sake.sakeMeterValue };
}

export function snapshotView(snapshot: Snapshot): PairingView {
    if ("recommendations" in snapshot) return {
        kind: "SAKE", inputLabel: snapshot.food, sakes: snapshot.recommendations, foods: [], personalized: snapshot.personalized,
    };
    const sake = snapshot.sake;
    return { kind: "FOOD", inputLabel: sake?.nameKo || sake?.nameJa || `사케 #${snapshot.sakeNo}`, sakes: [], foods: snapshot.recommends,
        selectedSake: sake ? { ...catalogProduct(sake), no: snapshot.sakeNo } : null };
}
