import { Suspense } from "react";
import { SakeCreate } from "@/components/admin/SakeRecord";

export default function Page() {
    return <Suspense fallback={<p role="status">등록 화면 준비 중…</p>}><SakeCreate /></Suspense>;
}
