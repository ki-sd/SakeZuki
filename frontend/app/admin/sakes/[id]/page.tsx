import { Suspense } from "react";
import SakeRecord from "@/components/admin/SakeRecord";

export default function Page() {
    return <Suspense fallback={<p role="status">상품 준비 중…</p>}><SakeRecord edit={false} /></Suspense>;
}
