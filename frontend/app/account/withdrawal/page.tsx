"use client";

import Header from "@/components/layout/Header";
import WithdrawalPanel from "@/components/account/WithdrawalPanel";

export default function WithdrawalPage() {
    return <><Header /><main id="main-content" className="page-shell py-8 sm:py-12"><WithdrawalPanel /></main></>;
}
