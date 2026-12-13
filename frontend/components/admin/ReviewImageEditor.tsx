"use client";

import Image from "next/image";
import {useEffect,useRef,useState,type FormEvent} from "react";
import {captureSession,requireSession} from "@/app/api/auth";
import {readAdminImage,reviewError} from "@/app/api/admin-review";
import {chooseReviewImage,readReviewPreview,stageReviewImage,type Choice,type Edit,type Preview,type ReviewImage} from "@/app/api/ugc-review";
import {useSessionGuard} from "@/components/auth/AuthProvider";
import {useAdminDenied} from "./AdminBoundary";
import ReviewCropCanvas from "./ReviewCropCanvas";
import {toPixels,wholeImage,type Dimensions} from "./review-crop";

export function ServerImage({url,alt}: {url:string;alt:string}) {
    return <Image unoptimized src={url} alt={alt} width={800} height={1200}
        className="mx-auto h-auto max-h-[30rem] w-auto max-w-full rounded border border-stone-200 object-contain"/>;
}

export function useReviewBlob(id:string, asset:string | null, edited:boolean) {
    const deny=useAdminDenied();
    const [result,setResult]=useState<{asset:string;blob:Blob;url:string;sha256?:string}>();
    const [error,setError]=useState<{asset:string;message:string}>();
    useEffect(() => {
        if (!asset) return;
        const controller=new AbortController();
        const origin=captureSession();
        let url="";
        const response=edited ? readReviewPreview(id,asset,controller.signal)
            : readAdminImage(id,asset,controller.signal).then(blob=>({blob}));
        void response.then(data=>{
            if (controller.signal.aborted) return;
            requireSession(origin);
            url=URL.createObjectURL(data.blob);
            setResult({asset,url,...data});
        }).catch(failure=>{
            if (controller.signal.aborted || origin.generation!==captureSession().generation) return;
            deny(failure);
            setError({asset,message:reviewError(failure)});
        });
        return ()=>{controller.abort();if (url) URL.revokeObjectURL(url);};
    },[asset,deny,edited,id]);
    return {result:result?.asset===asset ? result : undefined,error:error?.asset===asset ? error?.message : undefined};
}

export function SelectedReviewImage({id,asset,onVerified}: {id:string;asset:string;onVerified:(asset:string | null)=>void}) {
    const {result,error}=useReviewBlob(id,asset,true);
    return <div className="space-y-2">
        <h3 className="font-medium">현재 선택된 서버 이미지</h3>
        {error ? <p role="alert">{error}</p> : !result ? <p role="status">선택된 이미지를 확인하는 중…</p> :
            <>
                <ServerImage url={result.url} alt="현재 승인에 사용될 서버 이미지"/>
                <label className="flex items-start gap-2 text-sm">
                    <input type="checkbox" onChange={event=>onVerified(event.target.checked ? asset : null)}/>
                    이 서버 이미지에서 병 전체와 라벨을 확인했습니다.
                </label>
            </>}
    </div>;
}

type Prepared={receipt:Preview;url:string};

export default function ReviewImageEditor({id,review,busy,onReload,onSelect}:{id:string;review:ReviewImage;busy:boolean;
    onReload:()=>Promise<unknown>;onSelect:(pending:boolean)=>void;}) {
    const guard=useSessionGuard();
    const deny=useAdminDenied();
    const [source,setSource]=useState<{id:string;edited:boolean}>();
    const [upload,setUpload]=useState<File|null>(null);
    const [sourceCycle,setSourceCycle]=useState(0);
    const [rotation,setRotation]=useState(0);
    const [crop,setCrop]=useState(wholeImage);
    const [size,setSize]=useState<Dimensions|null>(null);
    const [reason,setReason]=useState("");
    const [prepared,setPrepared]=useState<Prepared>();
    const [progress,setProgress]=useState<"render"|"save"|null>(null);
    const [error,setError]=useState("");
    const [canRetry,setCanRetry]=useState(false);
    const [verified,setVerified]=useState(false);
    const request=useRef<AbortController|null>(null);
    const objectUrl=useRef<string|null>(null);
    const attempt=useRef<{key:string;edit:Edit;file:File|null}>(null);
    const existing=useReviewBlob(id,source?.id ?? null,source?.edited ?? false);
    const original=upload ?? existing.result?.blob;
    const disabled=busy || progress==="save";

    useEffect(()=>()=>{request.current?.abort();if(objectUrl.current) URL.revokeObjectURL(objectUrl.current);},[]);
    function invalidate() {
        request.current?.abort();
        request.current=null;
        if (objectUrl.current) URL.revokeObjectURL(objectUrl.current);
        objectUrl.current=null; attempt.current=null;
        setPrepared(undefined); setVerified(false); setProgress(null); setError(""); setCanRetry(false);
    }
    function load(id:string,edited:boolean) {
        invalidate(); setSourceCycle(value=>value+1); setSize(null); setCrop(wholeImage); setRotation(0); setUpload(null); setSource({id,edited});
    }
    async function render(event:FormEvent) {
        event.preventDefault();
        if (request.current || disabled || !original || !size || !reason.trim()) return;
        const controller=new AbortController();
        request.current=controller;
        const current=guard();
        const valid=()=>current() && request.current===controller && !controller.signal.aborted;
        const edit:Edit={expectedVersion:review.version,sourceAsset:source?.id,rotation,crop:toPixels(crop,size),reason:reason.trim()};
        // 오류로 응답을 잃은 경우에만 동일한 파일·본문·키를 다시 보낸다.
        const pending=attempt.current ?? {key:crypto.randomUUID(),edit,file:upload};
        attempt.current=pending;
        setProgress("render");setError("");setCanRetry(false);
        try {
            const receipt=await stageReviewImage(id,pending.edit,pending.key,pending.file,controller.signal);
            if (!valid()) return;
            const preview=await readReviewPreview(id,receipt.asset,controller.signal,receipt.sha256);
            if (!valid()) return;
            if(objectUrl.current) URL.revokeObjectURL(objectUrl.current);
            objectUrl.current=URL.createObjectURL(preview.blob);
            setPrepared({receipt,url:objectUrl.current});
            setVerified(false);
        } catch (failure) {
            if (valid()) {deny(failure);setError(reviewError(failure));setCanRetry(true);}
        } finally {
            if (valid()) {request.current=null;setProgress(null);}
        }
    }
    async function choose(mode:Choice) {
        if (request.current || disabled || !reason.trim() || (mode==="SELECT" && (!prepared || !verified))) return;
        const controller=new AbortController();
        request.current=controller;setProgress("save");onSelect(true);setError("");
        const guardNow=guard();
        const valid=()=>guardNow() && !controller.signal.aborted;
        try {
            await chooseReviewImage(id,review.version,mode,reason.trim(),mode==="SELECT" ? prepared?.receipt.asset : undefined,controller.signal);
        } catch (failure) {
            if (valid()) {deny(failure);setError(reviewError(failure));}
        } finally {
            if (valid()) {
                // 응답이 유실돼도 재호출 전에 새 리비전과 선택값을 읽는다.
                try {await onReload();} catch (failure) {if (valid()) {deny(failure);setError(reviewError(failure));}}
                onSelect(false);
                if (!controller.signal.aborted) {request.current=null;setProgress(null);}
            }
        }
    }

    return <section className="ui-panel min-w-0 space-y-4 p-4 sm:p-6" aria-labelledby="image-editor">
        <h2 id="image-editor" className="text-xl font-semibold">이미지 편집과 선택</h2>
        <p className="text-sm">사용자 첨부 {review.userAttachment ? "있음" : "없음"} · 관리자 선택 {review.selectedAsset ? "있음" : "없음"}</p>
        <form className="space-y-4" onSubmit={render}>
            <fieldset className="min-w-0 space-y-4" disabled={disabled}>
                <div className="flex flex-wrap gap-2">
                    {review.userAttachment && <button className="ui-button-secondary" type="button" disabled={!review.licenses.imageEdit}
                        onClick={()=>load(review.userAttachment!,false)}>사용자 첨부 편집</button>}
                    {review.selectedAsset && review.editableSelection && <button className="ui-button-secondary" type="button"
                        onClick={()=>load(review.selectedAsset!,true)}>선택한 교체 이미지 편집</button>}
                </div>
                {review.userAttachment && !review.licenses.imageEdit && <p className="text-sm">사용자 첨부를 편집하려면 원천 이미지의 편집·공개 이용허락이 필요합니다.</p>}
                <label className="block w-fit max-w-full text-sm">교체 이미지 (JPEG·PNG, 최대 10MiB)
                    <input className="peer sr-only" type="file" accept="image/jpeg,image/png" onChange={event=>{
                        const file=event.currentTarget.files?.[0];
                        event.currentTarget.value="";
                        if (!file) return;
                        invalidate();setSourceCycle(value=>value+1);setSize(null);setCrop(wholeImage);setRotation(0);setUpload(null);setSource(undefined);
                        if (!["image/jpeg","image/png"].includes(file.type)) {setError("JPEG 또는 PNG 이미지를 선택해 주세요.");return;}
                        if (file.size>10*1024*1024) {setError("파일은 10MiB 이하로 올려 주세요.");return;}
                        setUpload(file);
                    }}/>
                    <span aria-hidden="true" className="ui-button-secondary mt-1 block w-fit cursor-pointer peer-focus-visible:outline-2 peer-focus-visible:outline-offset-2">
                        파일 선택
                    </span>
                </label>
                {upload && <p className="break-all text-sm">교체 원본 · {upload.name}</p>}
                {existing.error && <p role="alert" className="text-sm">{existing.error}</p>}
                {source && !original && !existing.error && <p role="status">원본 이미지 확인 중…</p>}
                {original && <div className="space-y-3">
                    <div className="flex flex-wrap gap-2">
                        <button type="button" className="ui-button-secondary" onClick={()=>{invalidate();setRotation((rotation+270)%360);setCrop(wholeImage);}}>왼쪽 90°</button>
                        <button type="button" className="ui-button-secondary" onClick={()=>{invalidate();setRotation((rotation+90)%360);setCrop(wholeImage);}}>오른쪽 90°</button>
                        <button type="button" className="ui-button-secondary" onClick={()=>{invalidate();setCrop(wholeImage);}}>전체 선택</button>
                        <button type="button" className="ui-button-secondary" onClick={()=>{invalidate();setRotation(0);setCrop(wholeImage);}}>편집 초기화</button>
                    </div>
                    <div className="grid min-w-0 gap-4 md:grid-cols-2">
                        <ReviewCropCanvas key={sourceCycle} blob={original} rotation={rotation} crop={crop}
                            onCrop={value=>{invalidate();setCrop(value);}} onSize={setSize}/>
                        <div className="min-w-0 space-y-2">
                            <h3 className="text-sm font-medium">서버 결과 · 800 × 1200</h3>
                            {prepared ? <>
                                <ServerImage url={prepared.url} alt="편집한 서버 미리보기"/>
                                <label className="flex items-start gap-2 text-sm"><input type="checkbox" checked={verified}
                                    onChange={event=>setVerified(event.target.checked)}/>병과 라벨 전체가 보이는지 확인했습니다.</label>
                            </> : <p className="ui-state text-sm">크롭을 조정하고 서버에서 결과를 생성해 주세요.</p>}
                        </div>
                    </div>
                </div>}
                <label className="grid max-w-xl gap-1 text-sm">이미지 변경 사유
                    <input className="ui-input" value={reason} maxLength={500} onChange={event=>{invalidate();setReason(event.target.value);}}/>
                </label>
                <div className="flex flex-wrap gap-2">
                    <button type="submit" className="ui-button-secondary" disabled={!original || !size || !reason.trim() || !!progress}>
                        {progress==="render" ? "서버 미리보기 생성 중…" : canRetry ? "같은 편집 요청 다시 확인" : "서버 미리보기 생성"}
                    </button>
                    <button type="button" className="ui-button" disabled={!verified || !prepared || !!progress} onClick={()=>void choose("SELECT")}>이 이미지 선택</button>
                    {review.userAttachment && <button type="button" className="ui-button-secondary" disabled={!reason.trim() || !!progress}
                        onClick={()=>void choose("KEEP")}>기존 사용자 이미지 유지</button>}
                    {(review.userAttachment || review.selectedAsset) && <button type="button" className="ui-button-secondary" disabled={!reason.trim() || !!progress}
                        onClick={()=>void choose("EXCLUDE")}>이미지 제외</button>}
                </div>
            </fieldset>
        </form>
        {progress==="save" && <p role="status">새 관리자 리비전을 저장하는 중…</p>}
        {error && <div role="alert" className="space-y-2 text-sm text-red-800"><p>{error}</p>
            <button type="button" className="ui-button-secondary" disabled={!!progress} onClick={()=>void onReload().catch(failure=>deny(failure))}>최신 검수 상태 확인</button>
        </div>}
    </section>;
}
