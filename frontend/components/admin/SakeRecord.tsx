"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useParams, useRouter, useSearchParams } from "next/navigation";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type Product, createSake, listSakes, readSake, rightsRoot, root, sakeImageCapability, updateSake } from "@/app/api/adminSakes";
import { statusCode } from "@/app/api/admin-review";
import { errorMessage } from "@/app/api/auth";
import { searchCatalog, type Option } from "@/app/api/submissions";
import { useSessionGuard } from "@/components/auth/AuthProvider";
import { useAdminDenied } from "./AdminBoundary";
import { useAdminImagePolicy } from "./ImageRightsPanel";
import { getSakeTypeLabel } from "@/commons/sake";
import SakeHistory from "./SakeHistory";
import SakeImageEditor, { emptyImageDraft, SakeImageFile } from "./SakeImageEditor";
import AdminPageHeading from "./AdminPageHeading";
import { SakeLabel } from "./SakeDirectory";

const groups = [
    ["상품 기본 정보", [["nameKo", "한국어 상품명"], ["nameJa", "일본어 상품명"], ["nameKana", "가나"]]],
    ["양조장 및 분류", [["breweryNo", "양조장"], ["brandNo", "브랜드"], ["sakeType", "등급"]]],
    ["원료 및 제조 정보", [["riceKo", "주미 (한국어)"], ["rice", "주미 (일본어)"], ["yeastKo", "효모 (한국어)"],
        ["yeast", "효모 (일본어)"], ["polishingRatio", "정미율 (%)"]]],
    ["도수 및 맛", [["alcoholPercentage", "알코올 도수 (%)"], ["sakeMeterValue", "일본주도"], ["acidity", "산도"]]],
    ["기타 상품 정보", [["capacityMl", "용량 (ml)"], ["variant", "상품 구분"]]],
] as const;
const fields = groups.flatMap(([, entries]) => [...entries]);
type Field = typeof fields[number][0];
const required: Field[] = ["nameKo", "nameJa", "breweryNo"];
export const sakeFieldLabels = Object.fromEntries([...fields, ["sourceUrl", "출처 URL"], ["primaryImage", "대표 이미지"], ["imageRights", "이미지 권리 판단"], ["imageSource", "이미지 출처 도메인"], ["imageReason", "이미지 제거 사유"]]);
const ranges = new Set<Field>(["polishingRatio", "alcoholPercentage", "sakeMeterValue", "acidity"]);

function invalid(key: Field, value: string) {
    if (!value) return ["nameKo", "nameJa", "breweryNo"].includes(key) ? "필수 항목입니다." : "";
    if (key === "capacityMl" && (!/^[1-9]\d*$/.test(value) || Number(value) > 100000)) return "1~100000까지 정수로 입력하세요.";
    if (ranges.has(key)) {
        const [min, max] = key === "sakeMeterValue" ? [-1000, 1000] : [0, 100];
        const numbers = value.split(/ *~ */);
        if (numbers.length > 2 || numbers.some(n => !/^[+-]?\d{1,4}(\.\d{1,3})?$/.test(n) || +n < min || +n > max)
            || +numbers[0] > +numbers[1]) return min + "~" + max + " 이내에서 작은 값부터 소수 세 자리까지 입력하세요.";
    }
    return !value.trim() || [...value].length > (key === "nameKo" ? 1000 : 500) ? "공백과 글자 수를 확인하세요." : "";
}

function Choose({ label, brewery, pick }: { label: string; brewery: number | null; pick: (option: Option) => void }) {
    const [term, setTerm] = useState("");
    const [q, setQ] = useState("");
    const [page, setPage] = useState(0);
    const options = useQuery({ queryKey: ["sake-relation", brewery, q, page],
        queryFn: ({ signal }) => searchCatalog(brewery ? "brands" : "breweries", q, page, brewery, signal) });
    return <div className="space-y-2">
        <form className="flex gap-2" onSubmit={e => { e.preventDefault(); setQ(term.trim()); setPage(0); }}>
            <input className="ui-input min-w-0 flex-1" placeholder={label + " 이름"} aria-label={label + " 검색어"} maxLength={100}
                value={term} onChange={e => setTerm(e.target.value)} />
            <button className="ui-button-secondary">검색</button>
        </form>
        {options.isPending && <p role="status">조회 중…</p>}
        {options.isError && <p role="alert">조회에 실패했습니다. <button className="underline" onClick={() => void options.refetch()}>다시 조회</button></p>}
        {options.data?.items.length === 0 && <p>일치하는 항목이 없습니다.</p>}
        {options.data?.items.map(option => <button key={option.no} className="block min-h-11 text-left underline"
            onClick={() => pick(option)}>#{option.no} {option.ko} {option.ja}</button>)}
        {page > 0 && <button className="ui-button-secondary" onClick={() => setPage(page - 1)}>이전</button>}
        {options.data?.hasMore && <button className="ui-button-secondary" onClick={() => setPage(page + 1)}>다음</button>}
    </div>;
}

function useLeaveWarning(dirty: boolean) {
    useEffect(() => {
        if (!dirty) return;
        const message = "저장하지 않은 변경 사항이 있습니다. 이 페이지를 떠나시겠습니까?";
        function unload(e: BeforeUnloadEvent) { e.preventDefault(); e.returnValue = true; }
        function click(e: MouseEvent) {
            if (e.ctrlKey || e.metaKey || e.shiftKey || !(e.target instanceof Element)) return;
            if (e.target.closest("a[href]") && !window.confirm(message)) {
                e.preventDefault();
                e.stopPropagation();
            }
        }
        // 브라우저 기록 이동 시 폼이 해제되기 전에 취소할 수 있도록 한다.
        const navigation = (window as Window & { navigation?: EventTarget }).navigation;
        function back(e: Event) {
            if ((e as Event & { navigationType: string }).navigationType === "traverse" &&
                e.cancelable && !window.confirm(message)) e.preventDefault();
        }
        window.addEventListener("beforeunload", unload);
        document.addEventListener("click", click, true);
        navigation?.addEventListener("navigate", back);
        return () => {
            window.removeEventListener("beforeunload", unload);
            document.removeEventListener("click", click, true);
            navigation?.removeEventListener("navigate", back);
        };
    }, [dirty]);
}

const tabs = [["info", "기본 정보"], ["image", "이미지 관리"], ["history", "변경 이력"]] as const;
type RecordTab = typeof tabs[number][0];

function RecordView({ product, edit, query: search, types }: { product?: Product; edit: boolean; query: string; types: string[] }) {
    const params = new URLSearchParams(search);
    const rightsQuery = new URLSearchParams(params.get("rightsQuery") ?? "");
    const initialTab = params.get("tab");
    params.delete("tab");
    const [tab, setTab] = useState<RecordTab>(initialTab === "image" || initialTab === "history" ? initialTab : "info");
    const listParams = new URLSearchParams(params);
    listParams.delete("rightsQuery");
    const query = params.size ? "?" + params : "";
    const sake = product?.sake;
    const create = !sake;
    const router = useRouter();
    const [imageDraft, setImageDraft] = useState(emptyImageDraft);
    const [registeredNo, setRegisteredNo] = useState<number>();
    const imageCapability = useQuery({
        queryKey: ["sake-image-capability"],
        queryFn: ({ signal }) => sakeImageCapability(signal),
        enabled: create,
    });
    const [draft, setDraft] = useState<Partial<Record<Field, string>>>({});
    const [choices, setChoices] = useState<Record<string, string>>({});
    const [picker, setPicker] = useState<Field>();
    const [busy, setBusy] = useState(false);
    const [sourceUrl, setSourceUrl] = useState("");
    const [confirmAttempt, setConfirmAttempt] = useState(false);
    const submitting = useRef(false);
    const [error, setError] = useState("");
    const [saved, setSaved] = useState(false);
    const dialog = useRef<HTMLDialogElement>(null);
    const deny = useAdminDenied();
    const guard = useSessionGuard();
    const cache = useQueryClient();
    const rights = useAdminImagePolicy();
    const original = (key: Field) => String(sake?.[key] ?? "");
    const value = (key: Field) => draft[key] ?? original(key);
    const changed = fields.filter(([key]) => value(key) !== original(key));
    const url = sake ? root + "/" + sake.no : root;
    const sourceError = sourceUrl && !/^https?:\/\/[^\s/]+/i.test(sourceUrl) ? "HTTP 또는 HTTPS 출처 URL을 확인하세요." : "";
    const hasErrors = changed.some(([key]) => !!invalid(key, value(key))) ||
        (create && (required.some(key => !!invalid(key, value(key))) || !!sourceError));
    useLeaveWarning(!saved && (changed.length > 0 || !!sourceUrl || !!imageDraft.file));

    function display(key: Field, current: string) {
        if (!current) return "미등록";
        if (key !== "breweryNo" && key !== "brandNo") return current;
        const name = key === "breweryNo" ? sake?.breweryKo || sake?.breweryJa : sake?.brandKo || sake?.brandJa;
        return "#" + current + " " + (choices[key + current] || name || "");
    }

    async function save() {
        if (submitting.current || saved || !changed.length || hasErrors) return;
        submitting.current = true;
        const active = guard();
        setBusy(true);
        setError("");
        try {
            const inputs = Object.fromEntries(changed.map(([key]) => [key, value(key) || null]));
            const created = sake ? null : await createSake({ ...inputs, sourceUrl: sourceUrl || null });
            if (sake) await updateSake(sake, inputs);
            if (!active()) return;
            setSaved(true);
            void cache.invalidateQueries({ queryKey: ["admin-sakes"] });
            if (created) {
                if (imageDraft.file) setRegisteredNo(created.no);
                else router.replace(root + "/" + created.no + query);
            }
            if (sake) {
                void cache.invalidateQueries({ queryKey: ["admin-sake", String(sake.no)], refetchType: "none" });
                void cache.invalidateQueries({ queryKey: ["admin-sake-history", sake.no] });
            }
        } catch (cause) {
            if (!active()) return;
            deny(cause);
            setError(statusCode(cause) === 409 ? (create ? "등록할 수 없습니다. 동일 상품 또는 진행 중인 작업을 확인해 주세요."
                : errorMessage(cause) + " 최신 정보를 다시 조회한 뒤 수정하세요.")
                : statusCode(cause) === 422 ? errorMessage(cause) : "저장 결과를 확인할 수 없습니다. 최신 정보를 조회해 주세요.");
        } finally {
            submitting.current = false;
            if (active()) { setBusy(false); dialog.current?.close(); }
        }
    }

    if (registeredNo != null) return <>
        <div className="ui-panel space-y-2 p-5">
            <p role="status">상품이 등록되었습니다. 아래에서 이미지를 업로드하고 검수할 수 있습니다.</p>
            <Link className="underline" href={root + "/" + registeredNo + query}>등록한 상품 상세</Link>
        </div>
        <SakeImageEditor no={registeredNo} title={value("nameKo") || value("nameJa")} initial={imageDraft} />
    </>;
    if (saved && create) return <p role="status">등록한 상품으로 이동 중…</p>;
    if (saved) return <div className="ui-panel space-y-4 p-5">
        <p role="status">상품 정보를 저장했습니다.</p>
        <Link href={url + query} className="ui-button">상세 보기</Link>
    </div>;

    return <>
        <AdminPageHeading title={create ? "사케 신규 등록" : edit ? "사케 정보 수정" : "사케 상세"}
            action={<Link className="ui-button-secondary"
                href={root + (listParams.size ? "?" + listParams : "") + (sake ? "#sake-" + sake.no : "")}>목록으로</Link>} />
        {sake && <div className="ui-panel flex flex-wrap items-center justify-between gap-4 p-5">
            <SakeLabel item={sake} />
            <div className="flex flex-wrap gap-2">
                {rights.data?.enabled && <Link className="ui-button-secondary" href={rightsRoot + "/" + sake.no + (rightsQuery.size ? "?" + rightsQuery : "")}>이미지 공개 권리</Link>}
                {!edit && <Link className="ui-button" href={url + "/edit" + query}>정보 수정</Link>}
            </div>
        </div>}
        {sake && <div role="tablist" aria-label="상품 관리" className="flex flex-wrap gap-1 border-b border-stone-200"
            onKeyDown={event => {
                const offset = event.key === "ArrowRight" ? 1 : event.key === "ArrowLeft" ? -1 : 0;
                if (!offset && event.key !== "Home" && event.key !== "End") return;
                event.preventDefault();
                const index = tabs.findIndex(([key]) => key === tab);
                const nextIndex = event.key === "Home" ? 0 : event.key === "End" ? tabs.length - 1
                    : (index + offset + tabs.length) % tabs.length;
                const next = tabs[nextIndex][0];
                setTab(next);
                document.getElementById("tab-" + next)?.focus();
            }}>
            {tabs.map(([key, label]) => <button key={key} id={"tab-" + key} type="button" role="tab"
                tabIndex={tab === key ? 0 : -1} aria-controls={"panel-" + key} aria-selected={tab === key}
                onClick={() => setTab(key)}
                className={"min-h-11 border-b-2 px-3 text-sm focus-visible:outline-2 focus-visible:outline-teal-700 " +
                    (tab === key ? "border-teal-700 font-semibold text-teal-800" : "border-transparent text-stone-600")}>{label}</button>)}
        </div>}
        {sake && <div id="panel-image" role="tabpanel" aria-labelledby="tab-image" hidden={tab !== "image"}>
            <SakeImageEditor no={sake.no} title={sake.nameKo || sake.nameJa} readOnly={!edit} visible={tab === "image"}
                rightsHref={rightsRoot + "/" + sake.no + (rightsQuery.size ? "?" + rightsQuery : "")} />
        </div>}
        {sake && <div id="panel-history" role="tabpanel" aria-labelledby="tab-history" hidden={tab !== "history"}>
            {tab === "history" && <SakeHistory sakeNo={sake.no} labels={sakeFieldLabels} />}
        </div>}
        <div id={sake ? "panel-info" : undefined} role={sake ? "tabpanel" : undefined}
            aria-labelledby={sake ? "tab-info" : undefined} hidden={tab !== "info"} className="space-y-4">

        {groups.map(([group, entries]) => <section key={group} className="ui-panel space-y-4 p-5">
            <h2 className="font-semibold">{group}</h2>
            {edit && group === "도수 및 맛" && <p className="text-sm text-stone-600">
                수치는 단일값 또는 범위(예: 1.2 ~ 1.5)로 입력하세요. {!create && "선택 항목을 비우면 기존 값이 삭제됩니다."}
                {sake && !sake.hasProfile && " 추천 프로필이 없어 일본주도·정미율·산도는 수정할 수 없습니다."}
            </p>}
            <div className="grid gap-5 sm:grid-cols-2">
                {entries.map(([key, label]) => {
                    const dirty = value(key) !== original(key);
                    const problem = (dirty || (create && confirmAttempt)) && invalid(key, value(key));
                    const readOnly = !edit || (sake && !sake.hasProfile && ranges.has(key) && key !== "alcoholPercentage");
                    return <div key={key} className="min-w-0 space-y-1 break-words text-sm">
                        <label htmlFor={key} className="block text-stone-600">{label}
                            {edit && required.includes(key) && " (필수)"}
                            {dirty && !create && <strong className="ml-2 text-teal-800">변경</strong>}
                        </label>
                        {readOnly ? <p id={key}>{display(key, original(key))}</p> :
                            key === "breweryNo" || key === "brandNo" ? <>
                                <p>{display(key, value(key))}</p>
                                <button disabled={key === "brandNo" && !value("breweryNo")} className="min-h-11 underline disabled:opacity-60" onClick={() => setPicker(picker === key ? undefined : key)}>
                                    {picker === key ? "닫기" : label + " 선택"}
                                </button>
                                {key === "brandNo" && value(key) && <button className="ml-4 underline" onClick={() => setDraft({ ...draft, brandNo: "" })}>연결 해제</button>}
                                {picker === key && <Choose label={label} brewery={key === "brandNo" ? Number(value("breweryNo")) : null}
                                    pick={option => {
                                        const id = String(option.no);
                                        setChoices({ ...choices, [key + id]: option.ko || option.ja });
                                        setDraft({ ...draft, ...(key === "breweryNo" && id !== value(key) ? { brandNo: "" } : {}), [key]: id });
                                        setPicker(undefined);
                                    }} />}
                            </> : key === "sakeType" ?
                                <select id={key} className="ui-input w-full" value={value(key)} onChange={e => setDraft({ ...draft, [key]: e.target.value })}>
                                    <option value="">미등록</option>
                                    {types.map(t => <option key={t} value={t}>{getSakeTypeLabel(t)}</option>)}
                                </select> :
                                <input id={key} className="ui-input w-full" value={value(key)} aria-invalid={!!problem}
                                    aria-describedby={problem ? key + "-error" : undefined}
                                    onChange={e => setDraft({ ...draft, [key]: e.target.value })} />}
                        {problem && <p id={key + "-error"} className="text-red-700">{problem}</p>}
                    </div>;
                })}
            </div>
        </section>)}
        {create ? <section className="ui-panel space-y-2 p-5 text-sm">
            <h2 className="font-semibold">출처</h2>
            <label htmlFor="sourceUrl" className="block text-stone-600">출처 URL (선택)</label>
            <input id="sourceUrl" type="url" className="ui-input w-full" maxLength={1000} value={sourceUrl}
                aria-invalid={!!sourceError} aria-describedby="source-note"
                onChange={event => setSourceUrl(event.target.value)} />
            <p id="source-note">{sourceError || "출처는 미검증 상태로 등록됩니다."}</p>
        </section> : <section className="ui-panel space-y-2 break-all p-5 text-sm">
            <h2 className="font-semibold">출처 · 읽기 전용</h2>
            {product?.sources.length === 0 && <p>등록된 출처가 없습니다.</p>}
            {product?.sources.map((s, i) => <p key={i}>{s.system} · {s.status} · {s.url || "URL 미등록"}</p>)}
        </section>}
        {create && imageCapability.data && <section className="ui-panel space-y-3 p-5">
            <h2 className="font-semibold">대표 이미지 (선택)</h2>
            <p className="text-sm text-stone-600">상품 등록 후 이미지 업로드와 공개 권리 검수를 이어갑니다.</p>
            <SakeImageFile draft={imageDraft} onChange={setImageDraft} disabled={busy}/>
        </section>}
        {edit && <>
            {error && <p role="alert" className="text-red-700">{error} {!create && <Link className="underline" href={url + query}>다시 조회</Link>}</p>}
            <div className="flex flex-wrap justify-end gap-3">
                <Link href={url + query} className="ui-button-secondary">취소</Link>
                <button className="ui-button" disabled={busy || (!create && (!changed.length || hasErrors))}
                    onClick={() => { setConfirmAttempt(true); if (!hasErrors) dialog.current?.showModal(); }}>
                    {create ? "등록 내용 확인" : "변경 내용 확인 (" + changed.length + ")"}</button>
            </div>
            <dialog ref={dialog} aria-labelledby="changes" onCancel={e => { if (busy) e.preventDefault(); }}
                className="m-auto w-[min(92vw,32rem)] max-h-[85dvh] overflow-y-auto space-y-4 rounded-lg p-6 backdrop:bg-black/40">
                <h2 id="changes" className="text-lg font-semibold">{create ? "등록 내용 확인" : "변경 내용 확인"}</h2>
                {changed.map(([key, label]) => <div key={key} className="break-words text-sm">
                    <strong>{label}</strong>
                    {!create && <p className="text-stone-500">변경 전 · {display(key, original(key))}</p>}
                    <p>{!create && "변경 후 · "}{display(key, value(key))}</p>
                </div>)}
                {create && imageDraft.file && <p className="text-sm">상품 등록 후 선택한 이미지의 검수를 이어갑니다.</p>}
                {create && sourceUrl && <p className="break-all text-sm">출처 URL · {sourceUrl}</p>}
                <div className="flex justify-end gap-2">
                    <button disabled={busy} className="ui-button-secondary" onClick={() => dialog.current?.close()}>계속 수정</button>
                    <button disabled={busy} className="ui-button" onClick={() => void save()}>{busy ? "저장 중…" : create ? "등록 확정" : "저장 확정"}</button>
                </div>
            </dialog>
        </>}
        </div>
    </>;
}

export default function SakeRecord({ edit }: { edit: boolean }) {
    const { id } = useParams<{ id: string }>();
    const params = useSearchParams();
    const deny = useAdminDenied();
    const result = useQuery({ queryKey: ["admin-sake", id], refetchOnWindowFocus: false, refetchOnReconnect: false,
        queryFn: async ({ signal }) => {
            try { return await readSake(id, signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        } });
    if (result.isError) return <p role="alert" className="ui-state">
        {statusCode(result.error) === 404 ? "상품을 찾을 수 없습니다." : "상품을 조회하지 못했습니다."}
        <Link className="ml-3 underline" href={root + "?" + params}>목록으로</Link>
    </p>;
    if (!result.data || !result.isFetchedAfterMount) return <p role="status">상품 조회 중…</p>;
    return <RecordView key={id} product={result.data} types={result.data.types} edit={edit} query={"?" + params} />;
}

export function SakeCreate() {
    const params = useSearchParams();
    const deny = useAdminDenied();
    const result = useQuery({
        queryKey: ["admin-sake-options"],
        queryFn: async ({ signal }) => {
            try { return await listSakes(new URLSearchParams(), signal); }
            catch (error) { if (!signal.aborted) deny(error); throw error; }
        },
    });
    if (result.isError) return <p role="alert" className="ui-state">선택 항목을 불러오지 못했습니다.
        <button className="ml-3 underline" onClick={() => void result.refetch()}>다시 조회</button></p>;
    if (!result.data) return <p role="status">등록 화면 준비 중…</p>;
    return <RecordView types={result.data.types} edit query={"?" + params} />;
}
