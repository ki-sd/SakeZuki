import type {License, ReviewImage} from "@/app/api/ugc-review";
import {submissionDate} from "@/commons/submission-date";

function details(license:License|null) {
    if (!license) return "유효한 이용허락 필요";
    return `${submissionDate(license.acceptedAt)} 동의 · ${license.expiresAt ? submissionDate(license.expiresAt)+"까지" : "만료일 없음"}`;
}

export default function ReviewLicenseStatus({review}:{review:ReviewImage}) {
    const {information,image,imageEdit}=review.licenses;
    return <section className="ui-panel min-w-0 space-y-3 p-4 sm:p-6" aria-labelledby="licenses-title">
        <h2 id="licenses-title" className="text-xl font-semibold">자료별 이용허락</h2>
        <p className="text-sm">정책 버전 {review.policyVersion}</p>
        <dl className="grid gap-3 sm:grid-cols-[11rem_minmax(0,1fr)] text-sm">
            <dt className="font-medium">제보 정보 공개</dt><dd>{details(information)}</dd>
            {review.userAttachment && <>
                <dt className="font-medium">사용자 원천 공개</dt><dd>{details(image)}</dd>
                <dt className="font-medium">사용자 원천 편집·공개</dt><dd>{details(imageEdit)}</dd>
            </>}
            {review.independentSelection && <><dt className="font-medium">관리자 교체 이미지</dt><dd>별도의 출처와 공개 권리 근거가 필요합니다.</dd></>}
        </dl>
        {(!information || (review.userAttachment && !image && !review.independentSelection)) &&
            <a className="text-sm underline underline-offset-4" href="#actions">검수 처리에서 보완 요청</a>}
    </section>;
}
