package com.sakezuki.backend.auth.account;

import java.time.LocalDate;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/admin/recommendations")
@RequiredArgsConstructor
class RecommendationAdminController {
    private final RecommendationAdminRead read;

    @PostMapping("/search")
    ResponseEntity<RecommendationAdminRead.Page> search(@AuthenticationPrincipal Jwt jwt,
            @RequestBody RecommendationAdminRead.Search filters) {
        return body(read.search(jwt, filters));
    }

    @GetMapping("/{id}")
    ResponseEntity<RecommendationAdminRead.Detail> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return body(read.detail(jwt, id));
    }

    @GetMapping("/analytics")
    ResponseEntity<RecommendationAdminRead.Analytics> analytics(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate through,
            @RequestParam(defaultValue = "GENERAL") RecommendationAdminRead.Scope scope) {
        return body(read.analytics(jwt, from, through, scope));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<String> invalidParameter() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body("조회 조건의 형식을 확인해 주세요.");
    }

    private static <T> ResponseEntity<T> body(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
