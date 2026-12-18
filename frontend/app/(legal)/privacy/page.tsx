import type { Metadata } from "next";

export const metadata: Metadata = { title: "개인정보 처리방침 | SakeZuki" };

export default function PrivacyPage() {
    return <>
        <h1 className="text-3xl font-semibold">개인정보 처리방침</h1>
        <p>SakeZuki는 사케 정보와 AI 추천을 제공하는 포트폴리오 및 테스트 서비스입니다.</p>
        <section><h2 className="text-lg font-semibold">수집 항목과 이용 목적</h2>
            <p>공개 베타 가입 시 Google 계정 식별자를 저장합니다. Google이 확인한 이메일을 제공하면 함께 저장합니다. 이름, 선택 전화번호, 약관 버전과 동의 시각을 기록합니다. 기존 이메일 로그인에는 비밀번호 해시를 사용합니다. Google 로그인과 전화번호 입력으로 본인·성인확인을 처리하지 않습니다. 신규 회원의 주소와 생년월일은 받지 않습니다.</p>
            <p>온보딩을 이어가기 위해 표시 이름, 취향, 이용 목적, 개인화 선택과 예시 체험 기록을 저장합니다. 로그인에는 세션·갱신 토큰 관련 기록과 쿠키를, 추천에는 입력·결과·크레딧 기록을 사용합니다. 제보 시 제출 내용, 이미지와 검토 이력을 해당 회원과 연결합니다.</p></section>
        <section><h2 className="text-lg font-semibold">외부 서비스와 공개 범위</h2>
            <p>자동화된 혜택 신청을 막기 위해 Cloudflare Turnstile을 사용합니다. 위젯을 불러오면 Cloudflare가 IP 주소와 브라우저 신호 등을 처리할 수 있습니다. 서버는 검증 토큰을 Cloudflare에 보내고 재사용 방지를 위해 토큰 해시와 검증 시도·결과를 기록합니다.</p>
            <p>Google OAuth는 가입과 로그인에 사용합니다. 무료 추천 예시 체험에는 AI 요청이 발생하지 않습니다. Google Gemini에 음식 검색어 및 추천에 필요한 카탈로그 정보를 전달할 수 있으므로 추천 입력에 연락처를 넣지 마세요. 이미지 저장과 제공에는 Cloudflare R2를 사용할 수 있습니다. 비공개 제보 원문 및 첨부는 권한이 있는 사용자만 열람할 수 있습니다.</p></section>
        <section><h2 className="text-lg font-semibold">보유와 탈퇴</h2>
            <p>추천 기록은 기본 30일 동안 열람할 수 있으며 만료 후 정리 작업이 입력과 결과 내용을 비웁니다. 탈퇴 확정 시 계정 접근을 차단하고 개인정보와 개인 추천 기록을 정리합니다. 예약 정산과 첨부 정리 후 회원 행을 삭제합니다. 재가입 혜택 제한이 적용되면 이전 지급 여부를 확인하기 위해 소셜 식별자의 키 기반 해시와 제한 이력을 별도로 보관합니다.</p>
            <p>운영자 명칭, 개인정보 문의 연락처, 탈퇴 요청 절차, 원장·제보·백업 보존 기준, 외부 서비스의 위탁·국외이전 해당 여부와 시행일은 운영 공개 전에 확정합니다.</p></section>
    </>;
}
