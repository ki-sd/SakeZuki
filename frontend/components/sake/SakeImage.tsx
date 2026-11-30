"use client";

import Image from "next/image";
import {useEffect, useState} from "react";
import api from "@/app/api/axios";
import {authStore} from "@/app/api/auth";
import {useAuth} from "@/components/auth/AuthProvider";

const privateImage = /^\/api\/user\/catalog-images\/[1-9][0-9]*\/[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/;
const placeholder = "/images/sake-placeholder.png";

interface SakeImageProps {
    src: string | null;
    alt: string;
    fill?: boolean;
}

export default function SakeImage({src, alt, fill = true}: SakeImageProps) {
    const source = src || placeholder;
    if (privateImage.test(source)) return <PrivateImage src={source} alt={alt} fill={fill}/>;
    // A source change retires the old request and its error state together.
    return <ImageRequest key={source} src={source} alt={alt} fill={fill}/>;
}

function PrivateImage({src, alt, fill}: Required<Omit<SakeImageProps, "src">> & {src: string}) {
    const {status, generation} = useAuth();
    if (status !== "authenticated") return <ImageRequest src={placeholder} alt={alt} fill={fill}/>;
    return <PrivateImageRequest key={`${generation}:${src}`} src={src} alt={alt} fill={fill} generation={generation}/>;
}

function PrivateImageRequest({src, alt, fill, generation}: Required<Omit<SakeImageProps, "src">>
    & {src: string; generation: number}) {
    const [url, setUrl] = useState<string | null>(null);
    useEffect(() => {
        const controller = new AbortController();
        let objectUrl: string | null = null;
        void api.get<Blob>(src.slice(4), {signal: controller.signal, responseType: "blob"}).then(({data}) => {
            if (controller.signal.aborted || authStore.snapshot().generation !== generation
                    || !["image/png", "image/jpeg"].includes(data.type)) return;
            objectUrl = URL.createObjectURL(data);
            setUrl(objectUrl);
        }).catch(() => { /* Denied or unavailable private media leaves the placeholder. */ });
        return () => {
            controller.abort();
            if (objectUrl) URL.revokeObjectURL(objectUrl);
        };
    }, [src, generation]);
    return <ImageRequest key={url ?? placeholder} src={url ?? placeholder} alt={alt} fill={fill}/>;
}

function ImageRequest({src, alt, fill}: {src: string; alt: string; fill: boolean}) {
    const [failed, setFailed] = useState(false);
    const usingPlaceholder = failed || src === placeholder;
    const dimensions = fill ? {fill: true} : {width: 280, height: 350};
    return (
        <Image src={usingPlaceholder ? placeholder : src}
               alt={alt}
               {...dimensions}
               unoptimized
               onError={usingPlaceholder ? undefined : () => setFailed(true)}
               className={fill ? "object-contain" : "h-full w-full object-contain"}/>
    );
}
