"use client";

import Link from "next/link";
import { useAdminSections } from "@/components/admin/AdminNavigation";

export default function AdminPage() {
    const sections = useAdminSections();
    return <>
        <h1 className="text-2xl font-semibold">관리자 콘솔</h1>
        <ul className="ui-panel divide-y divide-stone-200" aria-label="관리 업무">
            {sections.map(({ href, title, description }) => <li key={href}>
                <Link href={href} className="flex min-w-0 items-center justify-between gap-4 rounded-lg p-5 hover:bg-stone-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-stone-700 sm:p-6">
                    <div className="space-y-1">
                        <h2 className="font-semibold">{title}</h2>
                        <p className="break-keep text-sm leading-6 text-stone-600">{description}</p>
                    </div>
                    <svg aria-hidden="true" className="size-5 shrink-0 text-stone-500" viewBox="0 0 24 24"
                        fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                        <path d="m9 6 6 6-6 6" />
                    </svg>
                </Link>
            </li>)}
        </ul>
    </>;
}
