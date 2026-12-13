import Link from "next/link";
import {ImageRightsLink} from "@/components/admin/ImageRightsPanel";
import { MemberManagementLink } from "@/components/admin/MemberManagementGate";

export default function AdminPage() {
    return <section className="ui-panel space-y-4 p-5">
        <h1 className="text-2xl font-semibold">관리자</h1>
        <nav aria-label="관리자 메뉴" className="flex flex-wrap gap-3">
            <Link className="ui-button" href="/admin/submissions">사케 제보 검수</Link>
            <MemberManagementLink />
            <ImageRightsLink />
        </nav>
    </section>;
}
