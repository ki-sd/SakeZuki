package com.sakezuki.backend.auth.account;

import com.sakezuki.backend.auth.withdrawal.WithdrawalPolicy;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
class MemberFeaturesController {
    private final MemberLifecycleProperties lifecycle;
    private final WithdrawalPolicy cleanup;

    record Features(boolean withdrawal, boolean adminMembers) {}

    @GetMapping("/api/auth/member-features")
    ResponseEntity<Features> features() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Features(lifecycle.isWithdrawalEnabled() && cleanup.enabled(), lifecycle.isAdminEnabled()));
    }
}
