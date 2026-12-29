package com.sakezuki.backend.credit;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.withdrawal.InitialBenefit;
import com.sakezuki.backend.identity.IdentityMapper;
import com.sakezuki.backend.identity.IdentityProperties;
import com.sakezuki.backend.onboarding.OnboardingService;
import com.sakezuki.backend.onboarding.VerifiedOnboardingAttempts;
import org.springframework.beans.factory.ObjectProvider;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@Slf4j
public class CreditTransactions {
    public static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");
    public static final String FREE = "ONBOARDING_FREE";
    public static final String LEGACY = "LEGACY";
    public static final int COST = 1;

    private final CreditMapper mapper;
    private final CreditGrantMapper grants;
    private final CreditProperties properties;
    private final AuthProperties auth;
    private final Clock clock;
    private final OnboardingService onboarding;
    private final IdentityMapper identity;
    private final IdentityProperties identityPolicy;
    private final ObjectProvider<VerifiedOnboardingAttempts> attempts;
    private final InitialBenefit initialBenefit;
    private final com.sakezuki.backend.recommend.CandidateRecommendationPolicy candidatePolicy;

    // 인증된 회원을 DB의 수명주기 키로 대조한다. 재가입하면 키가 달라진다.
    public boolean operatorAccount(Long member) {
        String hash = auth.getOperatorAccountHash();
        return !hash.isEmpty() && mapper.operatorAccount(member, hash);
    }

    // 설정 교체 후에도 예약 시점의 차감 여부로 정산한다. 유료 예약의 지급분 누락은 오류로 남긴다.
    private boolean uncharged(CreditMapper.Request request) {
        return request.creditGrantId() == null && request.creditServiceDate() == null
                && request.debitCategory() == null && request.debitCost() == null
                && !mapper.hasDebit(request.memberNo(), request.id());
    }

    public record Reservation(CreditMapper.Request request, boolean owner, OnboardingService.Taste taste) {}
    public record Approval(String category, Integer cost) {
        public Approval {
            if ((!LEGACY.equals(category) && !FREE.equals(category)) || cost == null || cost < 1)
                throw error(HttpStatus.BAD_REQUEST, "차감 범주와 비용을 확인해 주세요.");
        }

        public static Approval optional(String category, Integer cost) {
            return category == null && cost == null ? null : new Approval(category, cost);
        }
    }

    @Transactional
    public Reservation reserve(Long member, String key, String hash, String kind, String input) {
        return reserve(member, key, hash, kind, input, null);
    }

    @Transactional
    public Reservation reserve(Long member, String key, String hash, String kind, String input, Approval approval) {
        return reserve(member, key, hash, kind, input, approval, input);
    }

    @Transactional
    public Reservation reserve(Long member, String key, String hash, String kind, String input, Approval approval, String rawInput) {
        // All credit writers serialize on MEMBER then CREDIT_ACCOUNT before touching requests, usage or grants.
        if (!"ACTIVE".equals(mapper.lockMember(member))) throw error(HttpStatus.UNAUTHORIZED, "사용할 수 없는 계정입니다.");
        boolean cohort = mapper.onboardingSignup(member);
        if (cohort && !mapper.onboardingCreditComplete(member))
            throw error(HttpStatus.FORBIDDEN, "온보딩 완료 후 추천을 사용할 수 있습니다.");
        Long demoExpiry = mapper.demoExpiry(member);
        boolean demo = demoExpiry != null;
        if (demo && !auth.allowsDemo(demoExpiry))
            throw error(HttpStatus.UNAUTHORIZED, "체험 이용 시간이 종료되었습니다.");
        Long balance = demo ? null : mapper.lockBalance(member);
        if (!demo && balance == null && !mapper.verified(member))
            throw error(HttpStatus.FORBIDDEN, "추천을 사용할 크레딧 계정이 없습니다.");

        var existing = mapper.byKey(member, key);
        if (existing != null) {
            if (!existing.payloadHash().equals(hash) || !existing.kind().equals(kind)
                    || !Objects.equals(existing.debitCategory(), approval == null ? null : approval.category())
                    || !Objects.equals(existing.debitCost(), approval == null ? null : approval.cost()))
                throw error(HttpStatus.CONFLICT, "동일 요청 키의 입력 또는 차감 조건이 다릅니다.");
            return new Reservation(existing, false, null);
        }

        // 신규 주문은 trim 이전의 제어 문자까지 검사한다. 기존 키의 해시와 스냅샷 재생 규칙은 유지한다.
        if ("SAKE".equals(kind) && candidatePolicy.enabled())
            com.sakezuki.backend.recommend.PairingFood.parse(rawInput);
        var instant = clock.instant();
        long now = instant.getEpochSecond();
        LocalDate date = instant.atZone(SERVICE_ZONE).toLocalDate();
        var options = demo ? List.<CreditGrantMapper.Grant>of() : reconciled(member, balance);
        CreditGrantMapper.Grant selected = null;
        LocalDate usedOn = null;
        boolean charge = !demo && !operatorAccount(member);
        if (charge) {
            var usage = grants.usage(member, date);
            String category = approval == null ? LEGACY : approval.category();
            var summary = summarize(balance, options, usage, date, now, false, mapper.initialBenefitLimited(member));
            if (approval == null && (cohort || options.stream().anyMatch(grant -> FREE.equals(grant.source()))))
                throw new CreditApprovalChanged(summary);
            if (!summary.eligibleCategories().contains(category) || approval != null && approval.cost() != COST) {
                if (approval != null) throw new CreditApprovalChanged(summary);
                throw error(HttpStatus.PAYMENT_REQUIRED, "크레딧이 부족합니다. 충전 기능은 준비 중입니다.");
            }
            selected = options.stream()
                    .filter(grant -> category.equals(grant.source()) && usable(grant, now))
                    .findFirst().orElseThrow();
            if (selected.dailyLimited()) {
                usedOn = date;
                requireChange(usage == null ? grants.beginUsage(member, date, properties.getOnboardingDailyLimit())
                        : grants.changeUsage(member, date, 1), "usage-reserve");
            }
            change(member, selected.id(), -COST);
        } else if (approval != null) {
            throw error(HttpStatus.BAD_REQUEST, "무료 추천에는 차감 조건을 지정할 수 없습니다.");
        }

        var request = new CreditMapper.Request(UUID.randomUUID().toString(), member, key, hash, kind, input,
                "RESERVED", null, now, null, null, selected == null ? null : selected.id(), usedOn,
                approval == null ? null : approval.category(), approval == null ? null : approval.cost());
        mapper.reserve(request);
        if (charge) ledger(request, "RESERVE", -COST, balance - COST, now);
        var taste = !demo && "SAKE".equals(kind) ? onboarding.recommendationTaste(member) : null;
        return new Reservation(request, true, taste);
    }

    @Transactional
    public String complete(Long member, String id, String snapshot) {
        String status = mapper.lockMember(member);
        boolean demo = mapper.demoExpiry(member) != null;
        Long balance = demo ? null : mapper.lockBalance(member);
        var request = mapper.lockRequest(member, id);
        if (request == null || !"RESERVED".equals(request.status()))
            throw error(HttpStatus.CONFLICT, "처리가 종료된 요청입니다. 기록을 확인해 주세요.");
        boolean charge = !demo && !uncharged(request);
        if (charge) attributed(request, reconciled(member, balance));
        long now = clock.instant().getEpochSecond();
        requireChange(mapper.complete(id, "WITHDRAWN".equals(status) ? null : snapshot,
                now, now + properties.getHistoryRetention().getSeconds()), "complete");
        if (charge) ledger(request, "COMMIT", 0, balance, now);
        return snapshot;
    }

    @Transactional
    public void refund(Long member, String id, boolean timeout) {
        mapper.lockMember(member);
        boolean demo = mapper.demoExpiry(member) != null;
        Long balance = demo ? null : mapper.lockBalance(member);
        var request = mapper.lockRequest(member, id);
        if (request == null || !"RESERVED".equals(request.status())) return;
        long now = clock.instant().getEpochSecond();
        if (timeout && request.createdAtEpoch() >= now - properties.getReservationTimeout().getSeconds()) return;
        requireChange(mapper.fail(id, timeout ? "TIMED_OUT" : "FAILED"), "refund");
        if (demo || uncharged(request)) return;

        var grant = attributed(request, reconciled(member, balance));
        int cost = request.debitCost() == null ? COST : request.debitCost();
        if (request.creditServiceDate() != null)
            requireChange(grants.changeUsage(member, request.creditServiceDate(), -1), "usage-refund");
        change(member, grant.id(), cost);
        ledger(request, "REFUND", cost, balance + cost, now);
        if (expired(grant, now)) {
            change(member, grant.id(), -cost);
            ledger(request, "EXPIRE", -cost, balance, now);
        }
    }

    @Transactional
    public void expire(Long member, long grantId) {
        mapper.lockMember(member);
        Long balance = mapper.lockBalance(member);
        if (balance == null) return;
        long now = clock.instant().getEpochSecond();
        var selected = reconciled(member, balance).stream().filter(grant -> grant.id() == grantId).findFirst();
        if (selected.isEmpty()) return;
        var grant = selected.get();
        if (!expired(grant, now) || grant.remaining() == 0) return;
        long delta = -grant.remaining();
        change(member, grantId, delta);
        mapper.ledger(member, "GRANT:" + grantId, "EXPIRE", delta, balance + delta, now, grantId, null);
    }

    @Transactional(readOnly = true)
    public CreditSummary summary(Long member) {
        var instant = clock.instant();
        LocalDate date = instant.atZone(SERVICE_ZONE).toLocalDate();
        Long balance = mapper.balance(member);
        boolean pending = mapper.onboardingSignup(member) && !mapper.onboardingCreditComplete(member);
        return summarize(balance, reconciled(member, balance), grants.usage(member, date), date,
                instant.getEpochSecond(), pending, mapper.initialBenefitLimited(member));
    }

    @Transactional
    public void initializeOnboardingAccount(Long member) {
        createAccount(member);
    }

    @Transactional
    public void grantInitial(Long member) {
        if (!"ACTIVE".equals(mapper.lockMember(member)) || mapper.demoExpiry(member) != null
                || mapper.onboardingSignup(member))
            throw error(HttpStatus.FORBIDDEN, "이 계정에는 최초 크레딧을 지급할 수 없습니다.");
        grant(member, false);
    }

    @Transactional
    public CreditSummary completeOnboarding(Long member, long version, UUID attemptId) {
        var verifier = attempts.getIfAvailable();
        if (verifier == null || attemptId == null || version < 1)
            throw error(HttpStatus.FORBIDDEN, "온보딩 검증을 완료할 수 없습니다.");
        if (!"ACTIVE".equals(mapper.lockMember(member)) || mapper.demoExpiry(member) != null
                || !mapper.onboardingSignup(member))
            throw error(HttpStatus.FORBIDDEN, "이 계정에는 최초 크레딧을 지급할 수 없습니다.");
        mapper.lockBalance(member);
        if (mapper.hasInitialGrant(member) || mapper.initialBenefitLimited(member)) {
            if (mapper.onboardingCreditComplete(member)
                    && attemptId.toString().equals(mapper.completedAttempt(member, version))) return summary(member);
            throw error(HttpStatus.CONFLICT, "최초 지급 이력이 이미 있습니다.");
        }
        onboarding.requireCreditCompletionEligibility(member, version);
        var consent = identity.profile(member);
        if (consent == null || identityPolicy.getTermsVersion().isBlank() || identityPolicy.getPrivacyVersion().isBlank()
                || !identityPolicy.getTermsVersion().equals(consent.termsVersion())
                || !identityPolicy.getPrivacyVersion().equals(consent.privacyVersion()) || consent.consentedAtEpoch() <= 0)
            throw error(HttpStatus.FORBIDDEN, "현재 약관 동의를 확인해 주세요.");
        if (!verifier.consume(member, attemptId, version))
            throw error(HttpStatus.FORBIDDEN, "온보딩 검증을 완료할 수 없습니다.");
        grant(member, true);
        requireChange(mapper.markOnboardingComplete(member, version, attemptId.toString(),
                clock.instant().getEpochSecond()), "onboarding-complete");
        return summary(member);
    }

    private void grant(Long member, boolean onboarding) {
        Long balance = mapper.lockBalance(member);
        if (mapper.hasInitialGrant(member) || mapper.initialBenefitLimited(member)) return;
        if (balance == null) {
            createAccount(member);
            balance = 0L;
        }
        reconciled(member, balance);

        long now = clock.instant().getEpochSecond();
        int amount = onboarding ? properties.getOnboardingGrant() : properties.getInitialGrant();
        if (!initialBenefit.claim(member, amount > 0)) {
            requireChange(mapper.limitInitialBenefit(member), "initial-benefit-limit");
            return;
        }
        String category = onboarding ? FREE : LEGACY;
        Long expires = onboarding ? now + properties.getOnboardingValidity().getSeconds() : null;
        grants.initial(member, category, onboarding ? "onboarding-v1" : "legacy-v1", amount, now, expires, onboarding);
        long grantId = grants.initialId(member, category);
        if (amount != 0) requireChange(mapper.change(member, amount), "account-grant");
        mapper.ledger(member, "INITIAL", "GRANT", amount, balance + amount, now, grantId, null);
    }

    private void createAccount(Long member) {
        mapper.createAccount(member, 0);
        grants.createCheckpoint(member);
    }

    @Transactional
    public boolean settleWithdrawal(long member, long now) {
        // 예약 완료·환불과 같은 회원→계정 순서에서만 남은 무료분을 소멸한다.
        if (!"WITHDRAWN".equals(mapper.lockMember(member))) throw inconsistent("withdrawal-status");
        Long balance = mapper.lockBalance(member);
        if (mapper.outstanding(member)) return false;
        if (balance == null) return true;
        var options = reconciled(member, balance);
        for (var grant : options) {
            if (grant.remaining() == 0) continue;
            if (!FREE.equals(grant.source()) && !LEGACY.equals(grant.source())) throw inconsistent("withdrawal-grant-source");
            long delta = -grant.remaining();
            change(member, grant.id(), delta);
            balance += delta;
            mapper.ledger(member, "GRANT:" + grant.id(), "WITHDRAW_EXPIRE", delta, balance, now, grant.id(), null);
        }
        reconciled(member, balance);
        return true;
    }

    private List<CreditGrantMapper.Grant> reconciled(Long member, Long balance) {
        if (balance == null) return List.of();
        var options = grants.grants(member);
        if (options.stream().mapToLong(CreditGrantMapper.Grant::remaining).sum() != balance)
            throw inconsistent("grant-balance");
        if (!balance.equals(grants.ledgerBalance(member)))
            throw inconsistent("ledger-balance");
        return options;
    }

    private CreditGrantMapper.Grant attributed(CreditMapper.Request request, List<CreditGrantMapper.Grant> options) {
        var grant = options.stream().filter(option -> Objects.equals(request.creditGrantId(), option.id()))
                .findFirst().orElseThrow(() -> inconsistent("reservation-grant"));
        if (grant.dailyLimited() != (request.creditServiceDate() != null)
                || !grant.source().equals(request.debitCategory() == null ? LEGACY : request.debitCategory()))
            throw inconsistent("reservation-attribution");
        return grant;
    }

    private void change(Long member, long grantId, long delta) {
        requireChange(grants.change(member, grantId, delta), "grant-change");
        requireChange(mapper.change(member, delta), "account-change");
    }

    private void ledger(CreditMapper.Request request, String event, long delta, long balance, long now) {
        mapper.ledger(request.memberNo(), request.id(), event, delta, balance, now, request.creditGrantId(),
                request.creditServiceDate());
    }

    private CreditSummary summarize(Long balance, List<CreditGrantMapper.Grant> options, CreditGrantMapper.Usage usage,
                                    LocalDate date, long now, boolean pending, boolean initialBenefitLimited) {
        long legacy = 0;
        long free = 0;
        Long expiry = null;
        boolean hasExpired = false;
        for (var grant : options) {
            if (grant.expiredUnused() || (expired(grant, now) && grant.remaining() > 0)) hasExpired = true;
            if (!usable(grant, now)) continue;
            if (grant.dailyLimited()) {
                free += grant.remaining();
                if (expiry == null) expiry = grant.expiresAtEpoch();
            } else legacy += grant.remaining();
        }
        int used = usage == null ? 0 : usage.used();
        int limit = usage == null ? properties.getOnboardingDailyLimit() : usage.dailyLimit();
        int freeToday = pending ? 0 : (int) Math.min(free, limit - used);
        List<String> eligible = new ArrayList<>(2);
        if (freeToday > 0) eligible.add(FREE);
        if (!pending && legacy >= COST) eligible.add(LEGACY);
        return new CreditSummary(balance == null ? 0 : balance, pending ? 0 : legacy + freeToday, legacy, free,
                used, limit, freeToday, expiry, date.plusDays(1).atStartOfDay(SERVICE_ZONE).toEpochSecond(),
                List.copyOf(eligible), pending, hasExpired, COST, balance != null, initialBenefitLimited);
    }

    private static boolean expired(CreditGrantMapper.Grant grant, long now) {
        return grant.expiresAtEpoch() != null && now >= grant.expiresAtEpoch();
    }

    private static boolean usable(CreditGrantMapper.Grant grant, long now) {
        return grant.remaining() >= COST && !expired(grant, now);
    }

    private static void requireChange(int changed, String invariant) {
        if (changed != 1) throw inconsistent(invariant);
    }

    private static ResponseStatusException inconsistent(String invariant) {
        log.warn("credit_reconciliation_failed invariant={}", invariant);
        return error(HttpStatus.SERVICE_UNAVAILABLE, "크레딧 상태를 확인하는 중입니다. 잠시 후 다시 시도해 주세요.");
    }

    static ResponseStatusException error(HttpStatus status, String message) {
        return new ResponseStatusException(status, message);
    }
}
