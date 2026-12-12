import { memberStatuses, type AdminMember, type MemberStatus } from "@/app/api/adminMembers";

export function MemberStatusLabel({ status }: { status: MemberStatus }) {
    const style = status === "ACTIVE" ? "bg-emerald-50 text-emerald-900" :
        status === "SUSPENDED" ? "bg-amber-100 text-amber-950" : "bg-stone-100 text-stone-700";
    return <span className={`inline-block rounded-full px-2.5 py-1 text-xs font-semibold ${style}`}>{memberStatuses[status]}</span>;
}

export function loginMethods(member: AdminMember) {
    return [member.password && "비밀번호", member.google && "Google", member.naver && "네이버"]
        .filter(Boolean).join(" · ") || "연결된 수단 없음";
}
