"use client";

import Link from "next/link";
import {useEffect,useRef,useState,type FormEvent} from "react";
import {useQuery} from "@tanstack/react-query";
import {readMaterialPolicy,readRightsTargets,stopImageRights,type RightsTarget,type StopReason} from "@/app/api/ugc-review";
import {reviewError} from "@/app/api/admin-review";
import {useSessionGuard} from "@/components/auth/AuthProvider";
import {useAdminDenied} from "./AdminBoundary";

const reasons={RIGHTS:"이용 권리",PRIVACY:"개인정보 노출",REPORT:"신고 접수"} as const;

export function useAdminImagePolicy(){
    const deny=useAdminDenied();
    return useQuery({queryKey:["admin-image-policy"],queryFn:async ({signal})=>{
        try {return await readMaterialPolicy(signal,true);}
        catch(error){if (!signal.aborted) deny(error); throw error;}
    }});
}

export function ImageRightsLink(){
    const policy=useAdminImagePolicy();
    return policy.data?.enabled ? <Link className="ui-button-secondary" href="/admin/image-rights">이미지 공개 권리</Link> : null;
}

export default function ImageRightsPanel({initialSakeNo,pendingTarget,onStopped}:
    {initialSakeNo?:number;pendingTarget?:RightsTarget;onStopped?:()=>Promise<unknown>}) {
    const policy=useAdminImagePolicy();
    const [number,setNumber]=useState(initialSakeNo===undefined ? "" : String(initialSakeNo));
    const [search,setSearch]=useState(number);
    const [confirmation,setConfirmation]=useState<{target:RightsTarget;scope:"link"|"root"}>();
    const [busy,setBusy]=useState(false);
    const [message,setMessage]=useState("");
    const [error,setError]=useState("");
    const dialog=useRef<HTMLDialogElement>(null);
    const cancel=useRef<HTMLButtonElement>(null);
    const request=useRef<AbortController|null>(null);
    const form=useRef<HTMLFormElement>(null);
    const deny=useAdminDenied();
    const guard=useSessionGuard();
    useEffect(()=>()=>request.current?.abort(),[]);
    const targets=useQuery({queryKey:["image-rights",search],enabled:policy.data?.enabled===true && !!search,
        queryFn:async ({signal})=>{
            try {return await readRightsTargets(search,signal);}
            catch(failure){if (!signal.aborted) deny(failure);throw failure;}
        }});

    function open(target:RightsTarget,scope:"link"|"root"){
        form.current?.reset();setError("");setMessage("");setConfirmation({target,scope});
        dialog.current?.showModal();
        cancel.current?.focus();
    }
    async function apply(event:FormEvent<HTMLFormElement>){
        event.preventDefault();
        if (!confirmation || request.current) return;
        const reason=new FormData(event.currentTarget).get("reason") as StopReason;
        if (!Object.hasOwn(reasons,reason)) return;
        const controller=new AbortController();
        request.current=controller;setBusy(true);setError("");
        const current=guard();
        const valid=()=>current() && !controller.signal.aborted;
        try {
            await stopImageRights(confirmation.target,confirmation.scope,reason,controller.signal);
            if (!valid()) return;
            dialog.current?.close();
            setMessage(confirmation.scope==="link" ? "이 상품의 이미지 공개를 중단했습니다." : "원천 이미지와 파생본의 공개 권리를 철회했습니다.");
        } catch (failure) {
            if (valid()) {deny(failure);setError(reviewError(failure));}
        } finally {
            if (valid()) {
                try { if (onStopped) await onStopped(); if (search) await targets.refetch(); }
                catch (failure) { if (valid()) {deny(failure);setError(reviewError(failure));} }
                finally {if (valid()) setBusy(false);}
            }
            request.current=null;
        }
    }
    if (policy.isError) return <p role="alert" className="ui-state">{reviewError(policy.error)}</p>;
    if (!policy.data) return <p role="status" className="ui-state">이미지 권리 기능을 확인하는 중…</p>;
    if (!policy.data.enabled) return initialSakeNo===undefined ? <p className="ui-state">이미지 공개 권리 기능은 현재 사용할 수 없습니다.</p> : null;

    return <section className="ui-panel min-w-0 space-y-4 p-4 sm:p-6" aria-labelledby="rights-title">
        <h2 id="rights-title" className="text-xl font-semibold">이미지 공개 권리</h2>
        {!initialSakeNo && !pendingTarget && <form className="flex flex-wrap items-end gap-2" onSubmit={event=>{
            event.preventDefault();setMessage("");setError("");
            const clean=number.trim();
            if (!/^[1-9][0-9]{0,17}$/.test(clean)) {setError("올바른 상품 번호를 입력해 주세요.");return;}
            setSearch(clean);if (clean===search) void targets.refetch();
        }}>
            <label className="grid gap-1 text-sm">상품 번호<input className="ui-input" inputMode="numeric" value={number} onChange={event=>setNumber(event.target.value)}/></label>
            <button className="ui-button-secondary" type="submit">공개 이미지 조회</button>
        </form>}
        {search && targets.isPending && <p role="status">상품의 이미지 연결을 조회하는 중…</p>}
        {targets.isError && <p role="alert">{reviewError(targets.error)}{" "}<button className="underline" onClick={()=>void targets.refetch()}>다시 조회</button></p>}
        {!!search && targets.data?.length===0 && <p className="ui-state">상품에 연결된 관리 이미지가 없습니다.</p>}
        {(pendingTarget ? [pendingTarget] : targets.data)?.map(target=><div key={target.asset} className="space-y-2 border-t border-stone-200 pt-3">
            <p className="font-medium">{target.sakeNo ? `상품 #${target.sakeNo} · ${target.publiclyAvailable ? "공개 중" : "공개되지 않음"}` : "진행 중인 승인 이미지"}</p>
            <p className="break-all text-sm">자산 {target.asset}</p>
            <div className="flex flex-wrap gap-2">
                {target.sakeNo && <button className="ui-button-secondary" type="button" disabled={!target.publiclyAvailable || busy}
                    onClick={()=>open(target,"link")}>이 상품에서 공개 중단</button>}
                <button className="ui-button-secondary border-red-300 text-red-800" type="button" disabled={target.rootStopped || busy}
                    onClick={()=>open(target,"root")}>원천과 파생본 권리 철회</button>
            </div>
        </div>)}
        {message && <p role="status">{message}</p>}
        {!confirmation && error && <p role="alert">{error}</p>}
        <dialog ref={dialog} aria-labelledby="rights-confirm" className="m-auto w-[calc(100%-2rem)] max-w-lg rounded-xl bg-white p-5 backdrop:bg-black/40"
            onClose={()=>{setConfirmation(undefined);setError("");}} onCancel={event=>{if (busy) event.preventDefault();}}>
            <form ref={form} className="space-y-3" onSubmit={apply}>
                <h3 id="rights-confirm" className="text-lg font-semibold">{confirmation?.scope==="link" ? "이 상품에서 공개를 중단할까요?" : "원천과 파생본 권리를 철회할까요?"}</h3>
                {confirmation && <>
                    <p className="break-all text-sm">{confirmation.target.sakeNo ? `상품 #${confirmation.target.sakeNo} · ` : "승인 작업 · "}자산 {confirmation.target.asset}</p>
                    <p className="text-sm leading-6">{confirmation.scope==="link" ? "이 상품의 연결만 중단합니다. 다른 상품에 연결된 이미지는 유지됩니다." :
                        "이 원천과 파생본 전체에 적용됩니다. 진행 중인 승인에도 영향을 줄 수 있으며 R2 객체의 물리 삭제는 별도 절차입니다."}</p>
                    {confirmation.scope==="root" && <p className="break-all text-sm">원천 {confirmation.target.root}</p>}
                </>}
                <label className="grid gap-1 text-sm">중단 사유<select name="reason" className="ui-input" required defaultValue="" disabled={busy}>
                    <option value="">사유 선택</option>{Object.entries(reasons).map(([key,label])=><option key={key} value={key}>{label}</option>)}
                </select></label>
                {error && <p role="alert" className="text-red-800">{error}</p>}
                <div className="flex flex-wrap gap-2">
                    <button ref={cancel} className="ui-button-secondary" type="button" disabled={busy} onClick={()=>dialog.current?.close()}>돌아가기</button>
                    <button className="ui-button bg-red-800 hover:bg-red-900" type="submit" disabled={busy}>{busy ? "처리 중…" : "공개 권리 조치 확정"}</button>
                </div>
            </form>
        </dialog>
    </section>;
}
