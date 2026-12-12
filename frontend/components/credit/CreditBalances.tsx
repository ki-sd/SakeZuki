import type { CreditCategory, CreditSummary } from "@/app/api/account";

export const creditCategoryNames: Record<CreditCategory, string> = {
    ONBOARDING_FREE: "온보딩 무료 크레딧",
    LEGACY: "기존 크레딧",
};

const koreanTime = new Intl.DateTimeFormat("ko-KR", {
    timeZone: "Asia/Seoul", year: "numeric", month: "numeric", day: "numeric",
    hour: "2-digit", minute: "2-digit", hourCycle: "h23",
});

function CreditTime({ epoch }: { epoch: number }) {
    const time = new Date(epoch * 1000);
    return <time dateTime={time.toISOString()}>{koreanTime.format(time)} <span className="whitespace-nowrap">(한국 시간)</span></time>;
}

export default function CreditBalances({ credits }: { credits: CreditSummary }) {
    return <div className="space-y-2 text-sm leading-6">
        <p className="font-semibold tabular-nums">잔여 크레딧 {credits.legacyBalance + credits.onboardingFreeBalance}개</p>
        <dl className="grid grid-cols-[minmax(0,1fr)_auto] gap-x-4 gap-y-1 tabular-nums">
            <dt className="font-semibold">오늘 사용 가능</dt><dd className="text-right font-semibold">{credits.availableBalance}개</dd>
            <dt>{creditCategoryNames.ONBOARDING_FREE}</dt><dd className="text-right">{credits.onboardingFreeBalance}개</dd>
            <dt>{creditCategoryNames.LEGACY}</dt><dd className="text-right">{credits.legacyBalance}개</dd>
        </dl>
        {credits.initialBenefitLimited && <p role="status" className="break-keep text-stone-700">
            이전 가입 혜택이 확인되어 최초 무료 크레딧은 지급되지 않았습니다.
        </p>}
        {credits.grantPending && <p>지급 대기 중입니다. 최종 검증을 마치면 추천을 이용할 수 있습니다.</p>}
        {credits.freeExpiresAtEpoch != null && <div className="space-y-1 break-keep text-stone-600">
            <p>오늘 무료 사용 {credits.freeUsedToday}/{credits.freeDailyLimit}회 · 남은 추천 {credits.freeRemainingToday}회</p>
            {credits.onboardingFreeBalance > 0 && credits.freeRemainingToday === 0 && <p>오늘의 무료 사용 한도를 모두 사용했습니다.</p>}
            <p>가장 가까운 무료 만료 <CreditTime epoch={credits.freeExpiresAtEpoch} /></p>
            <p>다음 무료 한도 초기화 <CreditTime epoch={credits.resetsAtEpoch} /></p>
        </div>}
        {credits.hasExpiredGrant && <p>사용하지 않은 무료 크레딧이 만료되었습니다.</p>}
        {!credits.grantPending && credits.availableBalance === 0 && <p>지금 사용할 수 있는 크레딧이 없습니다. 이전 추천은 무료로 볼 수 있습니다.</p>}
    </div>;
}
