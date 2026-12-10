import { NextRequest, NextResponse } from "next/server";

export function proxy(request: NextRequest) {
    if (process.env.NODE_ENV !== "production") return NextResponse.next();
    const nonce = crypto.randomUUID();
    const cloudflare = "https://challenges.cloudflare.com";
    const policy = [
        "script-src 'self' 'nonce-" + nonce + "' " + cloudflare,
        "frame-src " + cloudflare + " https://www.google.com/maps/embed/",
        "object-src 'none'",
        "base-uri 'self'",
    ].join("; ");
    const headers = new Headers(request.headers);
    headers.set("Content-Security-Policy", policy);
    const response = NextResponse.next({ request: { headers } });
    response.headers.set("Content-Security-Policy", policy);
    response.headers.set("Cache-Control", "private, no-store");
    return response;
}

export const config = { matcher: "/onboarding" };
