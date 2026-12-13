"use client";

import {useEffect,useLayoutEffect,useRef,useState} from "react";
import ReactCrop, {type PercentCrop} from "react-image-crop";
import "react-image-crop/dist/ReactCrop.css";
import {fromPixels,rotatedDimensions,toPixels,type Dimensions} from "./review-crop";

export default function ReviewCropCanvas({blob,rotation,crop,onCrop,onSize}:{
    blob:Blob; rotation:number; crop:PercentCrop; onCrop:(crop:PercentCrop)=>void; onSize:(size:Dimensions | null)=>void;
}) {
    const [bitmap,setBitmap]=useState<ImageBitmap>();
    const [error,setError]=useState(false);
    const [zoom,setZoom]=useState(false);
    const canvas=useRef<HTMLCanvasElement>(null);
    useEffect(() => {
        let live=true;
        let owned:ImageBitmap|undefined;
        void createImageBitmap(blob,{imageOrientation:"from-image"}).then(value => {
            if (!live) { value.close(); return; }
            if (value.width>8192 || value.height>8192 || value.width*value.height>16_000_000) {
                value.close();setError(true);return;
            }
            owned=value;
            setBitmap(value);
        }).catch(() => {if (live) setError(true);});
        return () => {live=false; owned?.close();};
    },[blob]);
    useLayoutEffect(() => {
        if (!bitmap || !canvas.current) return;
        const size=rotatedDimensions(bitmap.width,bitmap.height,rotation);
        const {width,height}=size;
        const surface=canvas.current;
        surface.width=width; surface.height=height;
        const ctx=surface.getContext("2d");
        if (!ctx) return;
        ctx.fillStyle="#ffffff";
        ctx.fillRect(0,0,width,height);
        ctx.translate(width/2,height/2);
        ctx.rotate(rotation*Math.PI/180);
        ctx.drawImage(bitmap,-bitmap.width/2,-bitmap.height/2);
        onSize(size);
    },[bitmap,rotation,onSize]);
    if (error) return <p role="alert">이미지를 열 수 없습니다. 형식과 해상도를 확인해 주세요 (한 변 8,192px, 총 16MP 이하).</p>;
    const size=bitmap && rotatedDimensions(bitmap.width,bitmap.height,rotation);
    const pixels=size && toPixels(crop,size);
    return <div className="min-w-0 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2 text-sm">
            <span className="font-medium">회전한 편집 원본{size && " · "+size.width+" × "+size.height+" px"}</span>
            <button className="ui-button-secondary" type="button" aria-pressed={zoom} onClick={() => setZoom(!zoom)}>{zoom ? "화면에 맞춤" : "자세히 보기"}</button>
        </div>
        {!bitmap && <p role="status" className="ui-state">이미지를 읽는 중…</p>}
        <div className="max-h-[32rem] overflow-auto rounded border border-stone-200 bg-stone-100 p-2" tabIndex={zoom ? 0 : undefined}>
            <div className={zoom ? "w-[150%]" : "mx-auto w-fit max-w-full"}>
                <ReactCrop crop={crop} onChange={(_,percent)=>onCrop(percent)} disabled={!bitmap}
                    ariaLabels={{cropArea:"크롭 영역",nwDragHandle:"왼쪽 위 크기 조절",neDragHandle:"오른쪽 위 크기 조절",
                        seDragHandle:"오른쪽 아래 크기 조절",swDragHandle:"왼쪽 아래 크기 조절",
                        nDragHandle:"위쪽 크기 조절",eDragHandle:"오른쪽 크기 조절",sDragHandle:"아래쪽 크기 조절",wDragHandle:"왼쪽 크기 조절"}}>
                    <canvas ref={canvas} className={zoom ? "block h-auto w-full" : "block h-auto max-h-[29rem] max-w-full"}
                        aria-label="회전한 사케 이미지의 크롭 원본" role="img" hidden={!bitmap}/>
                </ReactCrop>
            </div>
        </div>
        {pixels && size && <fieldset className="grid grid-cols-2 gap-2 sm:grid-cols-4">
            <legend className="mb-2 text-sm font-medium">크롭 영역 (px)</legend>
            {([["x","왼쪽"],["y","위쪽"],["width","너비"],["height","높이"]] as const).map(([key,label]) => <label key={key} className="grid gap-1 text-sm">{label}
                <input className="ui-input w-full min-w-0" type="number" inputMode="numeric" min={key==="x" || key==="y" ? 0 : 1}
                    value={pixels[key]} onChange={event => onCrop(fromPixels({...pixels,[key]:Math.round(Number(event.target.value))},size))}/>
            </label>)}
        </fieldset>}
    </div>;
}
