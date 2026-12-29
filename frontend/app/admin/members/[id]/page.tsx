import MemberDetails from "@/components/admin/MemberDetails";
import MemberManagementGate from "@/components/admin/MemberManagementGate";
import { accountClasses } from "@/app/api/adminMembers";

export default async function MemberPage({ params, searchParams }: {
    params: Promise<{ id: string }>;
    searchParams: Promise<{ tab?: string; class?: string }>;
}) {
    const { id } = await params;
    const search = await searchParams;
    const classification = typeof search.class === "string" && Object.hasOwn(accountClasses, search.class) ? search.class : undefined;
    return <MemberManagementGate><MemberDetails key={id} id={id} initialTab={search.tab} classification={classification} /></MemberManagementGate>;
}
