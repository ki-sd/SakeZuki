import type { Metadata } from "next";

export const metadata: Metadata = { title: "이용약관 초안 | SakeZuki" };

export default function TermsPage() {
    return <>
        <h1 className="text-3xl font-semibold">이용약관</h1>
        <p className="rounded-lg bg-stone-100 p-4">검토용 초안입니다. 운영자 승인과 시행일 확정 전에는 가입 동의에 사용하지 않습니다.</p>

        <section><h2 className="text-lg font-semibold">서비스 범위</h2>
            <p>SakeZuki는 사케 제품 정보를 검색하고 열람하며 음식과 사케의 조합을 추천받는 서비스입니다. 제품 정보와 AI 추천은 참고용이며 오류가 있을 수 있습니다. 주류 판매·배송과 크레딧 결제는 제공하지 않습니다.</p></section>
        <section><h2 className="text-lg font-semibold">가입 및 계정</h2>
            <p>Google 계정으로 가입하며 확인된 이메일과 이름이 필요합니다. 전화번호는 선택 사항입니다. 회원은 본인의 계정을 사용하고, 타인의 계정이나 개인 이미지에 무단 접근해서는 안 됩니다.</p></section>
        <section><h2 className="text-lg font-semibold">AI 추천과 크레딧</h2>
            <p>공개 페어링 예시는 무료로 열람할 수 있습니다. 새 AI 추천은 1크레딧을 사용하며, 실패하거나 만료된 예약은 복구됩니다. 유효 기간 안에는 저장된 결과를 추가 차감 없이 다시 볼 수 있습니다. 일반 가입만으로 크레딧은 지급되지 않습니다.</p></section>
        <section><h2 className="text-lg font-semibold">제보 및 이미지</h2>
            <p>회원은 제품 정보와 권리를 갖거나 사용 허락을 받은 이미지를 제출할 수 있습니다. 운영자가 검토·승인한 제보의 정보와 공개 조건을 충족한 이미지는 카탈로그에 표시될 수 있습니다. 소유자 전용 이미지는 해당 소유자에게 제공됩니다. 권리 침해나 오류는 운영자에게 정정 또는 삭제를 요청할 수 있습니다.</p></section>
        <section><h2 className="text-lg font-semibold">탈퇴와 문의</h2>
            <p>탈퇴와 제출 콘텐츠에 관한 문의는 운영자 연락처로 접수하는 절차를 검토 중입니다. 탈퇴 시 계정, 승인된 제보와 관련 기록의 처리 기준은 개인정보 처리방침에 따릅니다.</p>
            <p>승인 전 확정 필요 항목 — 운영자 명칭, 공식 연락처, 문서 버전, 시행일.</p></section>
    </>;
}
