package com.sakezuki.backend.dashboard;

import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
class DashboardController {
    private final DashboardService dashboard;

    @GetMapping("/api/admin/dashboard")
    ResponseEntity<DashboardService.Report> read(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(dashboard.read(Long.parseLong(jwt.getSubject())));
    }
}
