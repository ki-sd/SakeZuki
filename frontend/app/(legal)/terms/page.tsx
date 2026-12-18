import type { Metadata } from "next";

export const metadata: Metadata = { title: "이용약관 | SakeZuki" };

export default function TermsPage() {
    return <>
        <h1 className="text-3xl font-semibold">이용약관</h1>
        <p>공개 베타 약관 · 버전 beta-terms-v1<br />시행일 <time dateTime="2026-12-18">2026년 12월 18일</time></p>
        <section><h2 className="text-lg font-semibold">서비스 범위</h2>
            <p>SakeZuki는 개인이 운영하는 공개 베타 서비스입니다. 사케 정보를 찾아보고 음식과 사케의 조합을 AI로 추천받을 수 있습니다. 주류를 판매하거나 배송하지 않으며 유료 결제와 크레딧 판매도 제공하지 않습니다.</p>
            <p>주류 정보는 해당 지역의 음주 가능 연령과 관련 법령을 지켜 이용해 주세요. AI 추천은 참고용이며 제품의 맛이나 품질을 보장하지 않습니다. 제품 설명과 사진이 실제 상품과 다를 수 있으니 라벨과 제조사 안내도 확인해 주세요.</p></section>
        <section><h2 className="text-lg font-semibold">가입과 계정 관리</h2>
            <p>공개 베타 가입이 열리면 초대 없이 Google 계정으로만 가입할 수 있습니다. 이름 입력과 이용약관 및 개인정보 처리방침 동의가 필요합니다. 전화번호는 선택 사항입니다. 이메일과 네이버로는 새로 가입할 수 없으며 기존 회원은 등록한 수단으로 로그인할 수 있습니다.</p>
            <p>Google 로그인은 본인확인이나 성인인증을 대신하지 않습니다. 베타에서는 PASS 인증과 데모 로그인을 제공하지 않습니다.</p>
            <p>계정을 다른 사람과 공유하지 말고 도용이 의심되면 로그인 세션을 종료한 뒤 문의해 주세요. 타인 계정 접근, 자동화된 대량 요청, 무료 혜택 반복 수령 등 부정 이용이 확인되면 계정이나 기능 이용을 제한할 수 있습니다.</p></section>
        <section><h2 className="text-lg font-semibold">무료 크레딧과 추천 기록</h2>
            <p>신규 가입 시 잔액은 0크레딧입니다. 표시 이름과 취향, 이용 목적을 설정하고 고정 추천 예시를 확인한 뒤 Cloudflare Turnstile 검증을 거쳐 온보딩을 완료하면 최초 10크레딧을 무료로 지급합니다. 최초 혜택은 한 번만 지급합니다. 이미 혜택을 받은 계정과 연결된 동일 소셜 계정으로 탈퇴 후 365일 이내에 다시 가입하면 온보딩은 완료할 수 있지만 최초 혜택은 다시 지급하지 않습니다.</p>
            <p>이 지급분은 지급 시점부터 14일 동안 한국 날짜 기준 하루 최대 3회 사용할 수 있습니다. 유효기간이 지나면 남은 지급분은 소멸합니다.</p>
            <p>새 추천은 이미 만든 결과를 활용해도 1크레딧이 듭니다. 추천 생성에 실패하면 예약한 크레딧과 사용 횟수를 복구합니다. 고정 예시 체험과 추천 기록에서 완료한 결과를 30일 동안 다시 보는 것은 무료입니다.</p></section>
        <section><h2 className="text-lg font-semibold">제보와 이미지 권리</h2>
            <p>이용 권한이 있는 자료만 제보해 주세요. 승인된 정보와 공개 권리가 유효한 이미지는 탈퇴 후에도 카탈로그에 남을 수 있습니다. 오류나 권리 침해가 의심되면 해당 상품 주소와 사유를 보내 주세요.</p></section>
        <section><h2 className="text-lg font-semibold">서비스 변경과 중단</h2>
            <p>베타 기간에는 기능과 제공 범위가 바뀔 수 있습니다. 점검이나 장애로 서비스가 일시 중단될 수 있으며 운영 여건에 따라 베타를 종료할 수 있습니다.</p></section>
        <section><h2 className="text-lg font-semibold">탈퇴와 문의</h2>
            <p>공개 베타에서는 마이페이지에서 연결된 Google 계정 또는 등록한 비밀번호로 다시 인증하고 탈퇴에 동의한 뒤 확정할 수 있습니다. 메뉴를 이용할 수 없거나 재인증이 어려우면 아래 이메일로 요청해 주세요. 메일 발송만으로 탈퇴가 완료되지는 않습니다.</p>
            <p>탈퇴가 확정되면 모든 로그인 세션이 종료되고 계정을 복구할 수 없습니다. 남은 무료 크레딧은 진행 중인 요청을 정산한 뒤 소멸합니다.</p>
            <p>SakeZuki 운영자 · <a className="underline" href="mailto:sakezuki.contact@gmail.com">sakezuki.contact@gmail.com</a></p></section>
    </>;
}
