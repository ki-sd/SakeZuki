"use client";

import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";
import Link from "next/link";
import { usePathname } from "next/navigation";
import { QueryClient, QueryClientProvider, useQuery } from "@tanstack/react-query";
import { accessDenied, checkAdminAccess, reviewError, statusCode } from "@/app/api/admin-review";
import { watchAccountChanges } from "@/app/api/auth";
import { useAuth } from "@/components/auth/AuthProvider";

const Deny = createContext<(error: unknown) => void>(() => {});
export const useAdminDenied = () => useContext(Deny);

function AdminQueries({ children }: { children: ReactNode }) {
    const [cache] = useState(() => new QueryClient({ defaultOptions: { queries: { retry: false } } }));
    useEffect(() => () => { cache.clear(); }, [cache]);
    return <QueryClientProvider client={cache}>{children}</QueryClientProvider>;
}

function VerifyAdmin({ member, generation, children }: { member: number; generation: number; children: ReactNode }) {
    const [denied, setDenied] = useState<unknown>(null);
    const access = useQuery({
        queryKey: ["admin-access", member, generation],
        queryFn: ({ signal }) => checkAdminAccess(signal),
        staleTime: 0, gcTime: 0, retry: false, refetchInterval: 15000,
        enabled: denied === null,
    });
    const reject = useCallback((error: unknown) => { if (accessDenied(error)) setDenied(error); }, []);
    const error = denied ?? access.error;
    if (error) return <div className="ui-panel space-y-3 p-4" role="alert">
        <p>{reviewError(error)}</p>
        <button className="ui-button-secondary" type="button" onClick={() => { setDenied(null); void access.refetch(); }}>
            관리자 권한 다시 확인
        </button>
        {statusCode(error) === 401 && <Link className="ml-3 underline" href="/login">다시 로그인</Link>}
    </div>;
    if (!access.data || !access.isFetchedAfterMount) return <p className="ui-state" role="status">관리자 권한을 확인하고 있습니다…</p>;
    return <Deny.Provider value={reject}>
        <AdminQueries>{children}</AdminQueries>
    </Deny.Provider>;
}

export default function AdminBoundary({ children }: { children: ReactNode }) {
    const { status, member, generation } = useAuth();
    const path = usePathname();
    useEffect(watchAccountChanges, []);
    if (status === "loading") return <p className="ui-state" role="status">로그인 상태를 확인하고 있습니다…</p>;
    if (!member) return <div className="ui-state"><p>관리자 화면은 로그인이 필요합니다.</p>
        <Link className="ui-button mt-3" href={`/login?returnTo=${encodeURIComponent(path)}`}>로그인</Link></div>;
    if (!member.roles.includes("ROLE_ADMIN")) return <p className="ui-state" role="alert">관리자 권한이 필요합니다.</p>;
    return <VerifyAdmin key={`${member.memberNo}:${generation}`} member={member.memberNo} generation={generation}>{children}</VerifyAdmin>;
}
