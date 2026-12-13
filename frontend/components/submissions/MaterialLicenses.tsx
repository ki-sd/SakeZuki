"use client";

import {useEffect,useRef,useState} from "react";
import {useQuery,useQueryClient} from "@tanstack/react-query";
import {acceptMaterial,readMaterialPolicy,readOwnerLicenses,type Material} from "@/app/api/ugc-review";
import {submissionError} from "@/app/api/submissions";
import {useAuth,useSessionGuard} from "@/components/auth/AuthProvider";
import {submissionDate} from "@/commons/submission-date";

export function useSubmissionPolicy() {
    const {member,generation}=useAuth();
    return useQuery({queryKey:["submission-material-policy",member?.memberNo,generation],
        queryFn:({signal})=>readMaterialPolicy(signal),enabled:!!member,retry:false});
}

export default function MaterialLicenses({id,version,onRefresh}:{id:string;version:number;onRefresh:()=>Promise<unknown>}) {
    const policy=useSubmissionPolicy();
    const cache=useQueryClient();
    const {member,generation}=useAuth();
    const guard=useSessionGuard();
    const key=["submission-material-licenses",member?.memberNo,generation,id,version];
    const query=useQuery({queryKey:key,queryFn:({signal})=>readOwnerLicenses(id,signal),enabled:policy.data?.enabled===true,retry:false});
    const [checked,setChecked]=useState<Partial<Record<Material,boolean>>>({});
    const [busy,setBusy]=useState<Material>();
    const [error,setError]=useState("");
    const active=useRef<AbortController|null>(null);
    useEffect(()=>()=>{active.current?.abort();},[]);
    if (policy.isError) return <p role="alert" className="text-sm">이용허락 정책을 확인하지 못했습니다. <button className="underline" onClick={()=>void policy.refetch()}>정책 다시 확인</button></p>;
    if (!policy.data?.enabled) return null;
    const terms=policy.data.terms;
    const versionName=policy.data.policyVersion;
    const status=query.data;
    if (query.isError) return <div role="alert" className="ui-panel p-4">{submissionError(query.error)}{" "}
        <button className="underline" onClick={()=>void query.refetch()}>이용허락 다시 확인</button></div>;
    if (!status) return <p role="status" className="ui-panel p-4">현재 리비전의 이용허락을 확인하는 중…</p>;
    if (status.version!==version) return <p role="status" className="ui-panel p-4">제보 버전이 바뀌었습니다.{" "}
        <button className="underline" type="button" onClick={()=>void onRefresh()}>최신 제보 확인</button></p>;
    const {licenses,sourceAsset}=status;
    async function save(material:Material) {
        if (active.current || !versionName || !checked[material]) return;
        if (material==="IMAGE" ? licenses.imageEdit : licenses.information) return;
        const controller=new AbortController();
        active.current=controller;
        const current=guard();
        const valid=()=>current() && !controller.signal.aborted;
        setBusy(material);setError("");
        try {
            const receipt=await acceptMaterial(id,version,versionName,material,material==="IMAGE" ? sourceAsset ?? undefined : undefined,controller.signal);
            if (!valid()) return;
            const field=material==="IMAGE" ? {image:receipt,imageEdit:receipt} : {information:receipt};
            cache.setQueryData(key,{...status,licenses:{...licenses,...field}});
            setChecked(value=>({...value,[material]:false}));
        } catch (failure) {
            if (valid()) setError(submissionError(failure).trim() || "이용허락 기록을 확인하지 못했습니다. 현재 상태를 확인한 뒤 다시 시도해 주세요.");
        } finally {
            if (valid()) {
                await query.refetch();
                if (valid()) setBusy(undefined);
                active.current=null;
            }
        }
    }
    return <section className="ui-panel space-y-4 p-5 sm:p-7" aria-labelledby="material-title">
        <h2 id="material-title" className="text-xl font-semibold">제보 자료 이용허락</h2>
        {terms?.development && <p className="text-sm text-stone-700">개발 검증용 문구 · {versionName}</p>}
        {terms && !terms.development && <p className="text-sm text-stone-700">문구 버전 {versionName}</p>}
        {!terms && <p role="status">현재 정책의 동의 문구를 확인할 수 없습니다.</p>}
        {([["INFORMATION","제보 정보",licenses.information,terms?.information],
           ...(sourceAsset ? [["IMAGE","첨부 이미지",licenses.imageEdit,terms?.image] as const] : [])] as const).map(([material,label,license,text])=>
            <div key={material} className="space-y-2 border-t border-stone-200 pt-3">
                <h3 className="font-medium">{label}</h3>
                {license ? <p role="status" className="text-sm">이용허락 기록 완료 · {submissionDate(license.acceptedAt)}
                    {license.expiresAt && " · 만료 "+submissionDate(license.expiresAt)}</p>
                    : <p className="text-sm text-stone-700">{status.writable ? "현재 자료에 대한 동의가 필요합니다." : "현재 자료에 대한 유효한 동의 기록을 확인할 수 없습니다."}</p>}
                {!license && status.writable && text && <div className="space-y-2">
                    <label className="flex items-start gap-2 text-sm leading-6">
                        <input className="mt-1" type="checkbox" checked={!!checked[material]} disabled={!!busy}
                            onChange={event=>setChecked({...checked,[material]:event.target.checked})}/>
                        <span>{text}</span>
                    </label>
                    <button type="button" className="ui-button-secondary" disabled={!checked[material] || !!busy}
                        onClick={()=>void save(material)}>{busy===material ? "동의를 확인하는 중…" : label+" 이용허락 기록"}</button>
                </div>}
            </div>)}
        {error && <p role="alert" className="text-sm text-red-800">{error}</p>}
    </section>;
}
