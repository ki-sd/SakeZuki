import MemberDirectory from "@/components/admin/MemberDirectory";
import MemberManagementGate from "@/components/admin/MemberManagementGate";
import { accountClasses } from "@/app/api/adminMembers";

export default async function MembersPage({ searchParams }: { searchParams: Promise<{ class?: string }> }) {
    const current = (await searchParams).class;
    const classification = typeof current === "string" && Object.hasOwn(accountClasses, current) ? current : undefined;
    return <MemberManagementGate><MemberDirectory key={classification} classification={classification} /></MemberManagementGate>;
}
