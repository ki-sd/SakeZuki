import { Suspense } from "react";
import SakeDirectory from "@/components/admin/SakeDirectory";

export default function Page() {
    return <Suspense fallback={<p role="status">목록 준비 중…</p>}><SakeDirectory /></Suspense>;
}
