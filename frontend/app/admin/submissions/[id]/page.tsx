import Link from "next/link";
import ReviewDetail from "@/components/admin/ReviewDetail";

export default async function ReviewPage({ params }: { params: Promise<{ id: string }> }) {
    const { id } = await params;
    return <><Link href="/admin/submissions" className="underline underline-offset-4">검수 목록</Link>
        <ReviewDetail key={id} id={id} />
    </>;
}
