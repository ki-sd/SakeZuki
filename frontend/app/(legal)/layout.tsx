import Link from "next/link";
import Header from "@/components/layout/Header";

export default function LegalLayout({ children }: { children: React.ReactNode }) {
    return <><Header /><main id="main-content" className="page-shell py-10 sm:py-14">
        <article className="ui-panel mx-auto max-w-3xl space-y-6 break-words p-6 text-sm leading-7 sm:p-9">
            {children}
            <nav aria-label="정책 문서" className="flex flex-wrap gap-x-5 gap-y-2 border-t border-stone-200 pt-4 underline">
                <Link href="/terms">이용약관</Link>
                <Link href="/privacy">개인정보 처리방침</Link>
            </nav>
        </article>
    </main></>;
}
