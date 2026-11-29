import Header from "@/components/layout/Header";
import AdminBoundary from "@/components/admin/AdminBoundary";

export default function AdminLayout({ children }: { children: React.ReactNode }) {
    return <><Header /><main id="main-content" className="page-shell min-w-0 space-y-5 py-6 sm:py-10">
        <AdminBoundary>{children}</AdminBoundary>
    </main></>;
}
