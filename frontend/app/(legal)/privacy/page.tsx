import type { Metadata } from "next";

export const metadata: Metadata = { title: "개인정보 처리방침 초안 | SakeZuki" };

export default function PrivacyPage() {
    return <>
        <h1 className="text-3xl font-semibold">개인정보 처리방침</h1>
        <p className="rounded-lg bg-stone-100 p-4">검토용 초안입니다. 운영자 승인과 시행일 확정 전에는 가입 동의에 사용하지 않습니다.</p>

        <section><h2 className="text-lg font-semibold">수집 항목과 이용 목적</h2>
            <p>가입·로그인에 Google이 확인한 이메일과 계정 식별자, 회원이 입력한 이름, 정책 버전별 동의 시각을 사용합니다. 선택 전화번호는 입력값을 인증 없이 보관하며 향후 본인확인 절차를 마련할 경우 활용할 수 있습니다. 신규 가입 시 주소와 생년월일을 수집하지 않습니다. 기존 주소와 전화번호는 이번 가입 정책 변경으로 자동 삭제하지 않습니다.</p>
            <p>로그인 세션 관리에 쿠키와 갱신 토큰 관련 기록을 사용합니다. AI 추천 요청·결과와 크레딧 원장은 추천 제공, 재열람 및 이상 차감 복구에 사용합니다. 제보에는 회원 식별자, 제보 내용, 첨부 이미지, 검토 이력이 연결됩니다.</p></section>
        <section><h2 className="text-lg font-semibold">외부 서비스와 공개 범위</h2>
            <p>Google OAuth로 로그인하고, AI 추천 요청 시 음식 검색어와 추천에 필요한 카탈로그 정보를 Google Gemini에 전달할 수 있습니다. 추천 입력에는 연락처 등 개인정보를 넣지 마세요. 이미지 보관·제공에는 Cloudflare R2를 사용할 수 있습니다. 공개 승인된 카탈로그 정보와 이미지는 공개 범위에 따라 제공됩니다. 제보 원문과 비공개 첨부에는 접근 권한을 적용합니다.</p>
            <p>연동별 처리 주체, 위탁 또는 국외 이전 해당 여부, 대상 국가·항목·기간은 운영 설정과 계약을 확인하여 확정합니다.</p></section>
        <section><h2 className="text-lg font-semibold">보유 기간과 탈퇴</h2>
            <p>추천 완료 기록의 재열람 기간은 기본 30일입니다. 기간 만료 후 정리 작업이 추천 입력과 결과 내용을 비웁니다. 탈퇴, 정정·삭제 요청, 백업과 동의·크레딧 원장·제보의 보존 기간 및 파기 방법은 운영 승인 전에 확정합니다. 현재 화면에서 직접 탈퇴하는 기능은 제공하지 않습니다.</p></section>
        <section><h2 className="text-lg font-semibold">운영자와 개인정보 문의</h2>
            <p>승인 전 확정 필요 항목 — 운영자 명칭, 개인정보 보호책임자와 연락처, 탈퇴·열람·정정·삭제 요청 방법, 보유 근거와 기간, 문서 버전 및 시행일.</p></section>
    </>;
}
