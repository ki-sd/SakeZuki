"use client";

import { useQuery } from "@tanstack/react-query";
import Link from "next/link";
import type { ReactNode } from "react";
import { getMemberFeatures, memberFeaturesKey } from "@/app/api/memberFeatures";

export function MemberManagementLink() {
    const features = useQuery({ queryKey: memberFeaturesKey, queryFn: getMemberFeatures, retry: false });
    return features.data?.adminMembers ? <Link className="ui-button-secondary" href="/admin/members">회원 관리</Link> : null;
}

export default function MemberManagementGate({ children }: { children: ReactNode }) {
    const features = useQuery({ queryKey: memberFeaturesKey, queryFn: getMemberFeatures, retry: false });
    if (features.isPending) return <p className="ui-state" role="status">회원 관리 기능을 확인하고 있습니다…</p>;
    if (features.isError) return <div className="ui-state" role="alert">
        <p>회원 관리 기능을 확인할 수 없습니다.</p>
        <button className="ui-button-secondary mt-3" onClick={() => void features.refetch()}>다시 확인</button>
    </div>;
    if (!features.data.adminMembers) return <div className="ui-state">
        <p>현재 회원 관리 기능을 이용할 수 없습니다.</p>
        <Link href="/admin" className="ui-button-secondary mt-3">관리자 홈</Link>
    </div>;
    return children;
}
