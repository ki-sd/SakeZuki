import type { ReactNode } from "react";
import MemberManagementGate from "@/components/admin/MemberManagementGate";
import { RecommendationNavigation } from "@/components/admin/RecommendationAdminUi";

export default function RecommendationLayout({ children }: { children: ReactNode }) {
    return <MemberManagementGate><div className="min-w-0 space-y-4">
        <RecommendationNavigation />
        {children}
    </div></MemberManagementGate>;
}
