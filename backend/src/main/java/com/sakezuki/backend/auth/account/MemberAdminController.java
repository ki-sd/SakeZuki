package com.sakezuki.backend.auth.account;

import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/members")
@RequiredArgsConstructor
class MemberAdminController {
    private final MemberLifecycle lifecycle;
    private final MemberAdminRead read;

    record ActionInput(MemberLifecycle.Action action, MemberLifecycle.Reason reason, Long revision, MemberLifecycle.AccountClass accountClass) {}

    @GetMapping
    ResponseEntity<MemberLifecycle.Page> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "30") int limit,
            @RequestParam(required = false) Long id, @RequestParam(required = false) MemberLifecycle.Status status,
            @RequestParam(required = false) MemberLifecycle.Kind kind) {
        return body(lifecycle.list(jwt, after, limit, id, status, kind));
    }

    @PostMapping("/search")
    ResponseEntity<MemberLifecycle.Page> search(@AuthenticationPrincipal Jwt jwt, @RequestBody MemberLifecycle.Search input) {
        return body(lifecycle.search(jwt, input));
    }

    @GetMapping("/{id}")
    ResponseEntity<MemberLifecycle.MemberView> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return body(lifecycle.detail(jwt, id));
    }

    @PostMapping("/{id}/actions")
    ResponseEntity<MemberLifecycle.Change> change(@AuthenticationPrincipal Jwt jwt,
            @PathVariable long id, @RequestBody ActionInput input) {
        return body(lifecycle.change(jwt, id, input.action(), input.reason(), input.revision(), input.accountClass()));
    }

    @GetMapping("/{id}/profile")
    ResponseEntity<MemberAdminRead.Profile> profile(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return body(read.profile(jwt, id));
    }

    @GetMapping("/{id}/preferences")
    ResponseEntity<MemberAdminRead.Preferences> preferences(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return body(read.preferences(jwt, id));
    }

    @GetMapping("/{id}/credits")
    ResponseEntity<MemberAdminRead.CreditView> credits(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
            @RequestParam(defaultValue = "0") int page) {
        return body(read.credit(jwt, id, page));
    }

    @GetMapping("/{id}/pairings")
    ResponseEntity<MemberAdminRead.PairingPage> pairings(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
            @RequestParam(defaultValue = "0") int page) {
        return body(read.pairings(jwt, id, page));
    }

    @GetMapping("/{id}/pairings/{request}")
    ResponseEntity<MemberAdminRead.PairingDetail> pairing(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
            @PathVariable UUID request) {
        return body(read.pairing(jwt, id, request));
    }

    @GetMapping("/{id}/submissions")
    ResponseEntity<MemberAdminRead.Submissions> submissions(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
            @RequestParam(defaultValue = "0") int page, @RequestParam(required = false) MemberAdminRead.SubmissionStatus status,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate through) {
        return body(read.submissions(jwt, id, page, status, from, through));
    }

    @GetMapping("/{id}/audit")
    ResponseEntity<MemberAdminRead.Page<MemberAdminRead.Audit>> audit(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
            @RequestParam(defaultValue = "0") int page) {
        return body(read.audit(jwt, id, page));
    }

    private static <T> ResponseEntity<T> body(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
