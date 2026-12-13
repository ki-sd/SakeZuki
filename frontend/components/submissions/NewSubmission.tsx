"use client";

import { useRef } from "react";
import { useRouter } from "next/navigation";
import { useQueryClient } from "@tanstack/react-query";
import { submitSake, submissionsPath, type SubmissionInput } from "@/app/api/submissions";
import { useAuth, useSessionGuard } from "@/components/auth/AuthProvider";
import SubmissionForm from "./SubmissionForm";
import {useSubmissionPolicy} from "./MaterialLicenses";

export default function NewSubmission() {
    const guard = useSessionGuard();
    const policy=useSubmissionPolicy();
    const router = useRouter();
    const cache = useQueryClient();
    const { member } = useAuth();
    const keys = useRef(new Map<string, string>());
    async function save(data: SubmissionInput) {
        const current = guard();
        const content = JSON.stringify(data);
        const key = keys.current.get(content) ?? crypto.randomUUID();
        keys.current.set(content,key);
        const result = await submitSake(data,key);
        if (!current()) return;
        void cache.invalidateQueries({ queryKey: ["my-submissions", member?.memberNo] });
        router.replace(`${submissionsPath}/${result.id}`);
    }
    return <div className="space-y-3">
        {policy.data?.enabled && <p className="text-sm text-stone-700">제보를 접수한 뒤 상세 화면에서 제보 정보와 첨부 이미지의 이용허락을 기록할 수 있습니다.</p>}
        <SubmissionForm onSave={save} />
    </div>;
}
