import Header from "@/components/layout/Header";
import AdminBoundary from "@/components/admin/AdminBoundary";
import AdminNavigation from "@/components/admin/AdminNavigation";

export default function AdminLayout({ children }: { children: React.ReactNode }) {
    return <><Header /><main id="main-content" className="page-shell min-w-0 py-6 sm:py-10">
        <AdminBoundary>
            <div className="grid min-w-0 grid-cols-1 items-start gap-6 lg:grid-cols-[12rem_minmax(0,1fr)] lg:gap-10">
                <AdminNavigation />
                <div className="min-w-0 space-y-5">{children}</div>
            </div>
        </AdminBoundary>
    </main></>;
}
