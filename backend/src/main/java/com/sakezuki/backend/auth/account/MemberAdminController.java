package com.sakezuki.backend.auth.account;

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

    record ActionInput(MemberLifecycle.Action action, MemberLifecycle.Reason reason) {}

    @GetMapping
    ResponseEntity<MemberLifecycle.Page> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") long after, @RequestParam(defaultValue = "30") int limit,
            @RequestParam(required = false) Long id, @RequestParam(required = false) MemberLifecycle.Status status,
            @RequestParam(required = false) MemberLifecycle.Kind kind) {
        return body(lifecycle.list(jwt, after, limit, id, status, kind));
    }

    @GetMapping("/{id}")
    ResponseEntity<MemberLifecycle.MemberView> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return body(lifecycle.detail(jwt, id));
    }

    @PostMapping("/{id}/actions")
    ResponseEntity<MemberLifecycle.Change> change(@AuthenticationPrincipal Jwt jwt,
            @PathVariable long id, @RequestBody ActionInput input) {
        return body(lifecycle.change(jwt, id, input.action(), input.reason()));
    }

    private static <T> ResponseEntity<T> body(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}
