"use client";

import { useParams } from "next/navigation";
import MemberDetails from "@/components/admin/MemberDetails";
import MemberManagementGate from "@/components/admin/MemberManagementGate";

export default function MemberPage() {
    const { id } = useParams<{ id: string }>();
    return <MemberManagementGate><MemberDetails key={id} id={id} /></MemberManagementGate>;
}
