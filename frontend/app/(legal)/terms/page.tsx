import type { Metadata } from "next";

export const metadata: Metadata = { title: "이용약관 | SakeZuki" };

export default function TermsPage() {
    return <>
        <h1 className="text-3xl font-semibold">이용약관</h1>
        <p>SakeZuki는 개인 개발자의 포트폴리오 및 소규모 테스트 서비스입니다.</p>
        <section><h2 className="text-lg font-semibold">서비스 범위</h2>
            <p>사케 제품 정보를 검색·열람하고, 음식과 사케의 조합을 AI로 추천받을 수 있습니다. 제품 정보와 추천에는 오류가 있을 수 있습니다. 주류 판매·배송 및 유료 크레딧 결제는 제공하지 않습니다.</p></section>
        <section><h2 className="text-lg font-semibold">가입과 체험</h2>
            <p>이메일·비밀번호 또는 Google 계정으로 가입할 수 있으며 이름과 정책 동의가 필요합니다. 전화번호는 선택입니다. 체험은 방문자별로 24시간 이용 가능합니다. 체험이 끝나면 해당 계정과 추천 기록에 다시 접속할 수 없습니다.</p>
            <p>신규 일반 회원에게 기본 10크레딧을 계정당 한 번 지급합니다. 새 추천은 1개를 사용하며, 실패한 예약은 복구합니다. 유효한 기록 재열람과 공개 예시는 무료입니다. 체험에는 차감이 없으며 모든 계정이 서비스의 생성 한도를 공유합니다.</p></section>
        <section><h2 className="text-lg font-semibold">콘텐츠 및 문의</h2>
            <p>권리가 있는 자료만 제보할 수 있습니다. 검토·승인된 정보와 공개 권리가 있는 이미지는 카탈로그에 표시될 수 있습니다. 다른 회원의 계정이나 비공개 자료에 접근해서는 안 됩니다.</p>
            <p>탈퇴, 자료 정정 및 권리 문의는 운영자가 확정한 공식 연락처로 요청할 수 있습니다. 운영자 명칭·연락처·시행일은 운영 공개 전에 확정합니다. 현재 화면에서 직접 탈퇴하는 기능은 제공하지 않습니다.</p></section>
    </>;
}
