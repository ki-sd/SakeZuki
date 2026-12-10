"use client";

import { useEffect, useRef, useState } from "react";

type WidgetOptions = {
    sitekey: string;
    action: string;
    cData: string;
    size: "compact";
    "response-field": false;
    retry: "never";
    "refresh-expired": "never";
    callback: (token: string) => void;
    "error-callback": () => void;
    "expired-callback": () => void;
    "timeout-callback": () => void;
};

type Turnstile = {
    render: (element: HTMLElement, options: WidgetOptions) => string;
    remove: (id: string) => void;
};

declare global {
    interface Window { turnstile?: Turnstile }
}

const scriptUrl = "https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit";
let loading: Promise<Turnstile> | undefined;

function loadWidget() {
    if (window.turnstile) return Promise.resolve(window.turnstile);
    if (loading) return loading;
    loading = new Promise<Turnstile>((resolve, reject) => {
        const script = document.createElement("script");
        script.src = scriptUrl;
        script.async = true;
        const timer = window.setTimeout(fail, 12000);
        function fail() {
            window.clearTimeout(timer);
            script.remove();
            reject(new Error("Turnstile script unavailable"));
        }
        script.onerror = fail;
        script.onload = () => {
            window.clearTimeout(timer);
            if (window.turnstile) resolve(window.turnstile);
            else fail();
        };
        document.head.append(script);
    }).catch((error: unknown) => {
        loading = undefined;
        throw error;
    });
    return loading;
}

export default function TurnstileWidget({ siteKey, action, attemptId, onToken, onExpired }: {
    siteKey: string; action: string; attemptId: string;
    onToken: (token: string | null) => void; onExpired: () => void;
}) {
    const container = useRef<HTMLDivElement>(null);
    const [message, setMessage] = useState("보안 검증을 불러오고 있습니다.");
    const [failed, setFailed] = useState(false);
    const [retry, setRetry] = useState(0);

    useEffect(() => {
        let active = true;
        let remove: (() => void) | undefined;
        const fail = () => {
            if (!active) return;
            onToken(null);
            setFailed(true);
            setMessage("보안 검증을 불러오지 못했습니다. 연결을 확인한 뒤 다시 시도해 주세요.");
        };
        const expire = () => {
            if (!active) return;
            onExpired();
            setMessage("보안 검증 시간이 지났습니다.");
        };
        void loadWidget().then(widget => {
            if (!active || !container.current) return;
            const id = widget.render(container.current, {
                sitekey: siteKey, action, cData: attemptId, size: "compact", "response-field": false,
                retry: "never", "refresh-expired": "never",
                callback: token => {
                    if (!active) return;
                    onToken(token);
                    setMessage("보안 확인을 마쳤습니다. 검증을 제출해 주세요.");
                },
                "error-callback": fail, "expired-callback": expire, "timeout-callback": expire,
            });
            remove = () => widget.remove(id);
            setMessage(current => current === "보안 검증을 불러오고 있습니다." ? "아래에서 보안 확인을 진행해 주세요." : current);
        }).catch(fail);
        return () => { active = false; remove?.(); };
    }, [siteKey, action, attemptId, onToken, onExpired, retry]);

    return <div className="space-y-3">
        <p role={failed ? "alert" : "status"} className="break-keep text-sm">{message}</p>
        <div ref={container} aria-label="Cloudflare 보안 확인" />
        {failed && <button type="button" className="ui-button-secondary" onClick={() => {
            setFailed(false);
            setMessage("보안 검증을 불러오고 있습니다.");
            setRetry(value => value + 1);
        }}>보안 확인 다시 불러오기</button>}
    </div>;
}
