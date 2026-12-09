import { useEffect, useRef, useState } from "react";
import type { CreditApproval, CreditCategory, CreditSummary } from "@/app/api/account";
import CreditBalances, { creditCategoryNames } from "./CreditBalances";

export default function CreditApprovalDialog({ credits, message, restoreFocus, close, confirm }: {
    credits: CreditSummary;
    message?: string;
    restoreFocus: () => void;
    close: () => void;
    confirm: (approval: CreditApproval) => void;
}) {
    const dialog = useRef<HTMLDialogElement>(null);
    const alert = useRef<HTMLParagraphElement>(null);
    const [category, setCategory] = useState<CreditCategory | undefined>(
        message ? undefined : credits.eligibleCategories[0],
    );
    useEffect(() => {
        const element = dialog.current;
        element?.showModal();
        alert.current?.focus();
        return () => {
            element?.close();
            restoreFocus();
        };
    }, [restoreFocus]);
    return <dialog ref={dialog} aria-labelledby="credit-approval-title"
        className="ui-panel inset-0 m-auto max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] max-w-lg overflow-auto p-5 backdrop:bg-black/45 sm:p-7"
        onCancel={event => { event.preventDefault(); close(); }}>
        <form className="space-y-4" onSubmit={event => {
            event.preventDefault();
            if (category && credits.eligibleCategories.includes(category)) confirm({ category, cost: credits.recommendationCost });
        }}>
            <h2 id="credit-approval-title" className="text-xl font-semibold">추천 크레딧 확인</h2>
            {message && <p ref={alert} role="alert" tabIndex={-1} className="rounded-md bg-amber-50 p-3 text-sm text-amber-950">{message}</p>}
            <p className="text-sm">새 추천 비용은 <strong>{credits.recommendationCost}크레딧</strong>입니다.</p>
            <CreditBalances credits={credits} />
            {credits.eligibleCategories.length > 0 && <fieldset>
                <legend className="font-medium">사용할 크레딧</legend>
                {credits.eligibleCategories.map(option => <label key={option} className="flex min-h-11 items-center gap-3 text-sm">
                    <input type="radio" name="credit-category" value={option} checked={category === option}
                        onChange={() => setCategory(option)} />
                    {creditCategoryNames[option]}
                </label>)}
            </fieldset>}
            <div className="flex flex-wrap gap-2">
                {credits.eligibleCategories.length > 0 && <button className="ui-button" disabled={!category}>차감하고 추천받기</button>}
                <button type="button" className="ui-button-secondary" onClick={close}>취소</button>
            </div>
        </form>
    </dialog>;
}
