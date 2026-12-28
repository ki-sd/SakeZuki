import { accountClasses, validMemberNumber } from "@/app/api/adminMembers";
import Link from "next/link";
import ReviewDetail from "@/components/admin/ReviewDetail";

export default async function ReviewPage({ params, searchParams }: {
    params: Promise<{ id: string }>;
    searchParams: Promise<{ member?: string; class?: string }>;
}) {
    const { id } = await params;
    const search = await searchParams;
    const member = typeof search.member === "string" && validMemberNumber(search.member) ? search.member : undefined;
    const classification = typeof search.class === "string" && Object.hasOwn(accountClasses, search.class) ? search.class : undefined;
    return <><Link href="/admin/submissions" className="underline underline-offset-4">검수 목록</Link>
        <ReviewDetail key={id} id={id} returnMember={member} classification={classification} />
    </>;
}
