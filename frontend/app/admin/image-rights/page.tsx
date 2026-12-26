import { Suspense } from "react";
import { redirect } from "next/navigation";
import SakeDirectory from "@/components/admin/SakeDirectory";

export default async function ImageRightsPage({ searchParams }: {
    searchParams: Promise<{ sakeNo?: string }>;
}) {
    const { sakeNo } = await searchParams;
    if (typeof sakeNo === "string" && /^[1-9][0-9]{0,18}$/.test(sakeNo)) redirect("/admin/image-rights/" + sakeNo);
    return <Suspense fallback={<p role="status">권리 목록을 준비하고 있습니다…</p>}><SakeDirectory rights /></Suspense>;
}
