"use client";

import Link from "next/link";
import {usePathname} from "next/navigation";
import {useAuth} from "@/components/auth/AuthProvider";
import {logout} from "@/app/api/auth";

function menuProps(active: boolean, inactiveColor = "text-stone-500") {
    return {
        "aria-current": active ? "page" as const : undefined,
        className: `flex h-full items-center border-b-2 transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-stone-700 ${active ? "border-stone-800 text-stone-900" : `border-transparent ${inactiveColor} hover:text-stone-900`}`,
    };
}

export default function Header (){
    // usePathname은 현재 브라우저 경로를 읽어 메뉴의 활성 상태를 바꾼다.
    // 이 값과 링크의 강조가 이동 직후 다시 렌더링되어야 하므로 Client Component다.
    const pathname=usePathname();
    const catalogActive = pathname === "/" || pathname.startsWith("/sake");
    const {status, member, logoutUnconfirmed, sessionRevoked}=useAuth();
    const isAdmin = member?.roles.includes("ROLE_ADMIN");
    const accountActive = pathname === "/account" || pathname.startsWith("/account/");
    const reviewActive = pathname === "/admin" || pathname.startsWith("/admin/");
    return (
        <header className={"border-b border-stone-200 bg-white"}>
            <div className={"page-shell flex min-h-16 flex-wrap items-center justify-between gap-3 py-2"}>
                <Link href={"/"} className={"shrink-0 rounded-sm focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-stone-700"}>
                    <img src={"/images/logo.png"} alt={"SakeZuki"} className={"h-10 w-auto object-contain sm:h-11"}/>
                </Link>

                <nav aria-label={"주 메뉴"} className={"flex w-full flex-wrap items-center gap-x-3 gap-y-3 pb-2 text-sm font-medium sm:w-auto sm:gap-x-6 sm:pb-0"}>
                    <Link href="/" {...menuProps(catalogActive)}>사케 목록</Link>
                    <Link href="/recommend" {...menuProps(pathname.startsWith("/recommend"))}>페어링</Link>
                    {status === "loading" ? <span className="text-xs text-stone-500" role="status">확인 중…</span> : member ? <>
                        {isAdmin ? <>
                            <Link href="/account" {...menuProps(accountActive, "text-stone-600")}>관리자 페이지</Link>
                            <Link href="/admin" {...menuProps(reviewActive, "text-stone-600")}>관리자 검수</Link>
                        </> : <Link href="/account" className="text-stone-600 hover:text-stone-900">마이페이지</Link>}
                        <button type="button" className="cursor-pointer text-stone-500" onClick={() => { void logout().catch(() => undefined); }}>로그아웃</button>
                    </> : <Link href={`/login?returnTo=${encodeURIComponent(pathname)}`} className="text-stone-600 hover:text-stone-900">로그인</Link>}
                </nav>
            </div>
            {logoutUnconfirmed && <p role="alert" className="page-shell pb-3 text-sm text-red-700">로그아웃을 완료하지 못했습니다. 서버에서 세션 종료가 확인되지 않았습니다.</p>}
            {sessionRevoked && <p role="status" className="page-shell pb-3 text-sm text-stone-700">현재 로그인 세션이 종료됐습니다. 사용할 수 있는 로그인 수단으로 다시 로그인해 주세요.</p>}
        </header>
    )
}
