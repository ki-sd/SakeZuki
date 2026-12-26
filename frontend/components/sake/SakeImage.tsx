"use client";

import axios from "axios";
import Image from "next/image";
import {useEffect, useState} from "react";
import api from "@/app/api/axios";
import {authStore, captureSession, requireSession} from "@/app/api/auth";
import {useAuth} from "@/components/auth/AuthProvider";
import {isManagedImageMime, loadManagedImage} from "./managed-image-request";

const managedImage = /^\/api\/(images\/sakes|user\/catalog-images)\/[1-9][0-9]*\/[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
const placeholder = "/images/sake-placeholder.png";

interface SakeImageProps {
    src: string | null;
    alt: string;
    fill?: boolean;
    onUnavailable?: () => void;
}

type ImageProps = Omit<SakeImageProps, "src" | "fill"> & {src: string; fill: boolean};

export default function SakeImage({src, alt, fill = true, onUnavailable}: SakeImageProps) {
    const source = src || placeholder;
    const route = managedImage.exec(source)?.[1];
    if (route === "user/catalog-images") return <PrivateImage src={source} alt={alt} fill={fill} onUnavailable={onUnavailable}/>;
    if (route === "images/sakes") return <ManagedImage key={source} src={source} alt={alt} fill={fill} onUnavailable={onUnavailable}/>;
    // Keep native browser loading for legacy images and fallback assets.
    return <ImageRequest key={source} src={source} alt={alt} fill={fill} onUnavailable={onUnavailable}/>;
}

function PrivateImage({src, alt, fill, onUnavailable}: ImageProps) {
    const {status, generation} = useAuth();
    if (status !== "authenticated") return <ImageRequest src={placeholder} alt={alt} fill={fill} onUnavailable={onUnavailable}/>;
    return <ManagedImage key={`${generation}:${src}`} src={src} alt={alt} fill={fill} generation={generation} onUnavailable={onUnavailable}/>;
}

function ManagedImage({src, alt, fill, generation, onUnavailable}: ImageProps & {generation?: number}) {
    const [url, setUrl] = useState<string | null>(null);
    useEffect(() => {
        const session = generation === undefined ? null : captureSession();
        if (session && (session.generation !== generation || session.memberNo === null)) return;
        const controller = new AbortController();
        let objectUrl: string | null = null;
        const checkSession = () => { if (session) requireSession(session); };
        const dispose = () => {
            controller.abort();
            if (objectUrl) URL.revokeObjectURL(objectUrl);
            objectUrl = null;
        };
        const unsubscribe = session && authStore.subscribe(() => {
            try { checkSession(); } catch { dispose(); }
        });

        void loadManagedImage(controller.signal, async signal => {
            if (session) {
                checkSession();
                try {
                    const {status, data} = await api.get<Blob>(src.slice(4), {
                        signal, responseType: "blob", _authSession: session, _authCallerSignal: signal,
                    });
                    return {status, blob: data};
                } catch (error) {
                    if (!axios.isAxiosError(error) || !error.response) throw error;
                    return {status: error.response.status, retryAfter: error.response.headers["retry-after"],
                        retry: error.response.headers["x-image-retry"] !== "no"};
                }
            }
            const response = await fetch(src, {signal, credentials: "omit", redirect: "error"});
            const mime = response.headers.get("content-type");
            const blob = response.status === 200 && mime && isManagedImageMime(mime)
                ? await response.blob() : undefined;
            if (!blob) await response.body?.cancel();
            return {status: response.status, blob, retryAfter: response.headers.get("retry-after"),
                retry: response.headers.get("x-image-retry") !== "no"};
        }).then(blob => {
            checkSession();
            if (controller.signal.aborted) return;
            if (!blob) { onUnavailable?.(); return; }
            objectUrl = URL.createObjectURL(blob);
            setUrl(objectUrl);
        }).catch(() => { if (!controller.signal.aborted) onUnavailable?.(); });
        return () => {
            unsubscribe?.();
            dispose();
        };
    }, [src, generation, onUnavailable]);

    return <ImageRequest key={url ?? placeholder} src={url ?? placeholder} alt={alt} fill={fill} onUnavailable={onUnavailable}/>;
}

function ImageRequest({src, alt, fill, onUnavailable}: ImageProps) {
    const [failed, setFailed] = useState(false);
    const usingPlaceholder = failed || src === placeholder;
    const dimensions = fill ? {fill: true} : {width: 280, height: 350};
    return (
        <Image src={usingPlaceholder ? placeholder : src}
               alt={alt}
               {...dimensions}
               unoptimized
               onError={usingPlaceholder ? undefined : () => { setFailed(true); onUnavailable?.(); }}
               className={fill ? "object-contain" : "h-full w-full object-contain"}/>
    );
}
