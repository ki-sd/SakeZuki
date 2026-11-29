import Link from "next/link";

export default function AdminPage() {
    return <section className="ui-panel space-y-4 p-5">
        <h1 className="text-2xl font-semibold">관리자</h1>
        <Link className="ui-button" href="/admin/submissions">사케 제보 검수</Link>
    </section>;
}
