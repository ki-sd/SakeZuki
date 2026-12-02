import type { Metadata } from "next";

export const metadata: Metadata = { title: "개인정보 처리방침 | SakeZuki" };

export default function PrivacyPage() {
    return <>
        <h1 className="text-3xl font-semibold">개인정보 처리방침</h1>
        <p>SakeZuki는 사케 정보와 AI 추천을 제공하는 포트폴리오 및 테스트 서비스입니다.</p>
        <section><h2 className="text-lg font-semibold">수집 항목과 이용 목적</h2>
            <p>계정에 이메일, 이름, 약관 버전과 동의 시각을 기록합니다. 이메일 가입은 비밀번호 해시를, Google 가입은 Google이 확인한 이메일과 계정 식별자를 보관합니다. 직접 입력한 이메일과 선택 전화번호를 인증 정보로 처리하지 않습니다. 신규 회원의 주소와 생년월일은 받지 않습니다.</p>
            <p>체험에는 임의 계정 식별자와 만료 시각을 사용합니다. 로그인에는 세션·갱신 토큰 관련 기록과 쿠키를, 추천에는 입력·결과·크레딧 기록을 사용합니다. 제보 시 제출 내용, 이미지와 검토 이력을 해당 회원과 연결합니다.</p></section>
        <section><h2 className="text-lg font-semibold">외부 서비스와 공개 범위</h2>
            <p>Google OAuth는 로그인에 사용합니다. Google Gemini에 음식 검색어 및 추천에 필요한 카탈로그 정보를 전달할 수 있으므로 추천 입력에 연락처를 넣지 마세요. 이미지 저장과 제공에는 Cloudflare R2를 사용할 수 있습니다. 비공개 제보 원문 및 첨부는 권한이 있는 사용자만 열람할 수 있습니다.</p></section>
        <section><h2 className="text-lg font-semibold">보유와 탈퇴</h2>
            <p>추천 기록은 기본 30일 동안 열람할 수 있으며 만료 후 정리 작업이 입력과 결과 내용을 비웁니다. 체험 로그인은 24시간 후 종료됩니다. 회원의 탈퇴·열람·정정·삭제 신청은 운영자가 확정한 공식 연락처로 접수합니다.</p>
            <p>운영자 명칭, 개인정보 문의 연락처, 탈퇴 요청 절차, 원장·제보·백업 보존 기준, 외부 서비스의 위탁·국외이전 해당 여부와 시행일은 운영 공개 전에 확정합니다.</p></section>
    </>;
}
