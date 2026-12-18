package com.sakezuki.backend.credit;

import com.sakezuki.backend.identity.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.Map;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/user")
public class AccountController {
    private final CreditMapper credits;
    private final CreditTransactions transactions;
    private final IdentityMapper identities;
    private final IdentityService verification;
    private final IdentityProperties policy;
    private final CreditProperties creditPolicy;
    private final PaidRecommendationService recommendations;
    private final com.sakezuki.backend.member.service.MemberService members;
    public record Consent(String termsVersion, String privacyVersion) {}
    public record Proof(String requestId, String proof) {}
    public record Condition(String kind, String food, Long sakeNo) {}
    public record Match(CreditMapper.History match) {}

    @PostMapping("/recommendations/match")
    public ResponseEntity<Match> match(@AuthenticationPrincipal Jwt jwt, @RequestBody Condition input) {
        var condition = com.sakezuki.backend.recommend.RecommendationCondition.of(input.kind(), input.food(), input.sakeNo());
        // 안내용 조회와 유료 요청을 분리해 확인만으로 예약·AI 호출이 발생하지 않게 한다.
        return privateResult(new Match(credits.latestMatching(Long.valueOf(jwt.getSubject()), condition.hash(), Instant.now().getEpochSecond())));
    }

    @GetMapping("/account")
    public ResponseEntity<?> account(@AuthenticationPrincipal Jwt jwt) {
        Long member = Long.valueOf(jwt.getSubject());
        var profile = identities.profile(member);
        var summary = transactions.summary(member);
        var details = members.getLoginData(member);
        boolean demo = details.getDemoExpiresAtEpoch() != null;
        return privateResult(Map.ofEntries(
                Map.entry("name", details.getName()),
                Map.entry("demo", demo),
                Map.entry("creditExempt", transactions.operatorAccount(member)),
                Map.entry("recommendationEnabled", demo || summary.accountPresent() && !summary.grantPending()),
                Map.entry("credits", summary),
                Map.entry("verified", profile != null && profile.verifiedAtEpoch() != null && profile.adult()),
                Map.entry("balance", summary.balance()),
                Map.entry("verificationAvailable", !demo && verification.available()),
                Map.entry("termsVersion", policy.getTermsVersion()), Map.entry("privacyVersion", policy.getPrivacyVersion()),
                Map.entry("termsUrl", policy.getTermsUrl()), Map.entry("privacyUrl", policy.getPrivacyUrl()),
                Map.entry("historyDays", creditPolicy.getHistoryRetention().toDays()),
                Map.entry("initialGrant", creditPolicy.getInitialGrant())));
    }

    @PostMapping("/verification/start")
    public ResponseEntity<?> start(@AuthenticationPrincipal Jwt jwt, @RequestBody Consent consent) {
        return privateResult(verification.start(nonDemo(jwt), consent.termsVersion(), consent.privacyVersion()));
    }
    @PostMapping("/verification/complete")
    public ResponseEntity<?> complete(@AuthenticationPrincipal Jwt jwt, @RequestBody Proof proof) {
        verification.complete(nonDemo(jwt), proof.requestId(), proof.proof());
        return account(jwt);
    }
    @GetMapping("/recommendations")
    public ResponseEntity<?> history(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page) {
        return privateResult(credits.history(Long.valueOf(jwt.getSubject()), Instant.now().getEpochSecond(), offset(page, 30)));
    }
    @GetMapping(value = "/recommendations/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        var request = credits.byId(Long.valueOf(jwt.getSubject()), id);
        if (request == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "추천 기록을 찾을 수 없습니다.");
        String snapshot = recommendations.replay(request);
        // 기존 JSON 계약을 바꾸지 않고 상세 화면에 필요한 시각만 헤더로 전달한다.
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Recommendation-Type", request.kind())
                .header("X-Recommendation-Completed-At", request.completedAtEpoch().toString())
                .header("X-Recommendation-Expires-At", request.expiresAtEpoch().toString()).body(snapshot);
    }
    @GetMapping("/credits/ledger")
    public ResponseEntity<?> ledger(@AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "0") int page) {
        return privateResult(credits.entries(Long.valueOf(jwt.getSubject()), offset(page, 50)));
    }
    private Long nonDemo(Jwt jwt) {
        Long member = Long.valueOf(jwt.getSubject());
        if (credits.demoExpiry(member) != null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return member;
    }

    private int offset(int page, int size) {
        if (page < 0 || page > 10000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "페이지를 확인해 주세요.");
        return page * size;
    }
    private <T> ResponseEntity<T> privateResult(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}
