package com.sakezuki.backend.onboarding;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/user/onboarding")
@RequiredArgsConstructor
class OnboardingVerificationController {
    private final OnboardingVerification verification;

    record Issue(Long version, Boolean renew) {}
    record Token(Long version, String token) {}
    record Complete(Long version, UUID attemptId) {}

    @GetMapping("/verification/policy")
    ResponseEntity<?> policy() {
        return response(verification.policy());
    }

    @GetMapping("/verification")
    ResponseEntity<?> current(@AuthenticationPrincipal Jwt jwt, @RequestParam long version) {
        return response(verification.read(member(jwt), version(version), null));
    }

    @GetMapping("/verification/{id}")
    ResponseEntity<?> read(@AuthenticationPrincipal Jwt jwt, @RequestParam long version, @PathVariable UUID id) {
        return response(verification.read(member(jwt), version(version), id));
    }

    @PostMapping("/verification")
    ResponseEntity<?> issue(@AuthenticationPrincipal Jwt jwt, @RequestBody Issue input) {
        return response(verification.issue(member(jwt), version(input.version()), Boolean.TRUE.equals(input.renew())));
    }

    @PostMapping("/verification/{id}/submit")
    ResponseEntity<?> submit(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestBody Token input) {
        return response(verification.submit(member(jwt), version(input.version()), id, input.token()));
    }

    @PostMapping("/complete")
    ResponseEntity<?> complete(@AuthenticationPrincipal Jwt jwt, @RequestBody Complete input) {
        return response(verification.complete(member(jwt), version(input.version()), input.attemptId()));
    }

    private static long member(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }

    private static long version(Long version) {
        if (version == null || version < 1) throw new IllegalArgumentException("진행 버전을 확인해 주세요.");
        return version;
    }

    private static ResponseEntity<?> response(Object body) {
        if (body == null) return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
