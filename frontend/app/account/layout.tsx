import type { Metadata } from "next";
export const metadata: Metadata = { title: "마이페이지 | SakeZuki", robots: { index: false, follow: false } };
export default function AccountLayout({ children }: { children: React.ReactNode }) { return children; }
