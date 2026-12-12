import MemberDirectory from "@/components/admin/MemberDirectory";
import MemberManagementGate from "@/components/admin/MemberManagementGate";

export default function MembersPage() {
    return <MemberManagementGate><MemberDirectory /></MemberManagementGate>;
}
