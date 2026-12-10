package com.sakezuki.backend.onboarding;

import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/user/onboarding")
@RequiredArgsConstructor
public class OnboardingController {
    private final OnboardingService service;
    private final OnboardingRateLimit limits;

    @GetMapping
    ResponseEntity<OnboardingService.State> read(@AuthenticationPrincipal Jwt jwt) {
        return response(service.read(member(jwt)));
    }

    @PutMapping("/profile")
    ResponseEntity<OnboardingService.State> profile(@AuthenticationPrincipal Jwt jwt,
                                                     @RequestBody OnboardingService.ProfileInput input) {
        limits.check(member(jwt), OnboardingRateLimit.Operation.SAVE);
        return response(service.profile(member(jwt), input));
    }

    @PutMapping("/preferences")
    ResponseEntity<OnboardingService.State> preferences(@AuthenticationPrincipal Jwt jwt,
                                                         @RequestBody OnboardingService.PreferencesInput input) {
        limits.check(member(jwt), OnboardingRateLimit.Operation.SAVE);
        return response(service.preferences(member(jwt), input));
    }

    @PostMapping("/experience")
    ResponseEntity<OnboardingService.State> start(@AuthenticationPrincipal Jwt jwt,
                                                   @RequestBody OnboardingService.StartInput input) {
        limits.check(member(jwt), OnboardingRateLimit.Operation.SAVE);
        return response(service.start(member(jwt), input));
    }

    @PostMapping("/experience/confirm")
    ResponseEntity<OnboardingService.State> finish(@AuthenticationPrincipal Jwt jwt,
                                                    @RequestBody OnboardingService.FinishInput input) {
        limits.check(member(jwt), OnboardingRateLimit.Operation.SAVE);
        return response(service.finish(member(jwt), input));
    }

    private static long member(Jwt jwt) {
        return Long.parseLong(jwt.getSubject());
    }

    private static ResponseEntity<OnboardingService.State> response(OnboardingService.State state) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(state);
    }
}
