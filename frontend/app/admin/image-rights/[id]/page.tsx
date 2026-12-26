import { Suspense } from "react";
import ImageRightsDetail from "@/components/admin/ImageRightsDetail";

export default function Page() {
    return <Suspense fallback={<p role="status">권리 상세를 준비하고 있습니다…</p>}><ImageRightsDetail /></Suspense>;
}
