"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useAdminImagePolicy } from "./ImageRightsPanel";
import { useMemberFeatures } from "./MemberManagementGate";

const home = {
    href: "/admin", label: "대시보드",
    icon: "M3 10 12 3l9 7v11h-7v-7h-4v7H3z",
};

export function useAdminSections() {
    const members = useMemberFeatures();
    const images = useAdminImagePolicy();
    return [
        {
            href: "/admin/sakes", label: "사케 관리", title: "사케 관리",
            icon: "M9 3h6v5l3 5v8H6v-8l3-5ZM6 14h12M9 7h6",
            enabled: true,
        },
        {
            href: "/admin/submissions", label: "검수 관리", title: "사케 제보 검수",
            icon: "M8 5H5v16h14V5h-3M8 3h8v4H8zM8 14l3 3 5-6",
            enabled: true,
        },
        {
            href: "/admin/members", label: "회원 관리", title: "회원 관리",
            icon: "M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0ZM4 21a8 6 0 0 1 16 0",
            enabled: members.data?.adminMembers,
        },
        {
            href: "/admin/recommendations", label: "추천 관리", title: "추천 운영 관리",
            icon: "M4 19h16M6 15l4-4 4 2 4-6",
            enabled: members.data?.adminMembers,
        },
        {
            href: "/admin/image-rights", label: "이미지 공개 권리", title: "이미지 공개 권리",
            icon: "M3 4h18v16H3zM3 17l5-5 4 4 4-5 5 6M16 8h.01",
            enabled: images.data?.enabled,
        },
    ].filter(section => section.enabled);
}

export default function AdminNavigation() {
    const path = usePathname();
    const sections = useAdminSections();
    return <nav aria-label="관리자 메뉴"
        className="grid grid-cols-2 gap-1 border-b border-stone-200 pb-4 sm:flex sm:flex-wrap lg:sticky lg:top-6 lg:flex-col lg:border-b-0 lg:p-0">
        {[home, ...sections].map(({ href, label, icon }) => {
            const active = path === href || (href !== home.href && path.startsWith(href + "/"));
            return <Link key={href} href={href} aria-current={active ? "page" : undefined}
                className={`flex min-h-11 items-center gap-2 rounded-md px-2 py-2 text-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-stone-700 sm:px-3 ${active
                    ? "bg-stone-800 font-semibold text-white" : "font-medium text-stone-600 hover:bg-stone-100 hover:text-stone-900"}`}>
                <svg aria-hidden="true" className="size-4 shrink-0" viewBox="0 0 24 24" fill="none"
                    stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
                    <path d={icon} />
                </svg>
                {label}
            </Link>;
        })}
    </nav>;
}
