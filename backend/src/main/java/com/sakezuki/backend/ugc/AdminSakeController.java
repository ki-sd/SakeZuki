package com.sakezuki.backend.ugc;

import com.sakezuki.backend.recommend.service.GenerationGuard;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.concurrent.atomic.AtomicLong;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/sakes")
class AdminSakeController {
    private final AdminSakeService service;
    private final GenerationGuard generation;

    @GetMapping
    ResponseEntity<AdminSakeService.Page> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String region,
            @RequestParam(defaultValue = "") String type, @RequestParam(required = false) Boolean image,
            @RequestParam(defaultValue = "0") long after) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.list(Long.parseLong(jwt.getSubject()), q, region, type, image, after));
    }

    record Created(long no) {}

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Created> create(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) throws IOException {
        var data = UgcRequestJson.read(request, AdminSakeService.Create.class);
        var id = new AtomicLong();
        generation.editCatalog(() -> id.set(service.create(Long.parseLong(jwt.getSubject()), data)));
        return ResponseEntity.created(URI.create("/api/admin/sakes/" + id.get()))
                .cacheControl(CacheControl.noStore()).body(new Created(id.get()));
    }

    @GetMapping("/{id}/history")
    ResponseEntity<SakeChangeHistory.Page> history(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
                                                    @RequestParam(required = false) Long before) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.history(Long.parseLong(jwt.getSubject()), id, before));
    }

    @GetMapping("/{id}")
    ResponseEntity<AdminSakeService.Product> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.detail(Long.parseLong(jwt.getSubject()), id));
    }

    @PatchMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> edit(@AuthenticationPrincipal Jwt jwt, @PathVariable long id,
                              HttpServletRequest request) throws IOException {
        var patch = UgcRequestJson.read(request, AdminSakeService.Patch.class);
        generation.editCatalog(() -> service.edit(Long.parseLong(jwt.getSubject()), id, patch));
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<String> invalid() {
        return ResponseEntity.unprocessableContent().body("검색 조건과 상품 번호를 확인해 주세요.");
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<String> duplicate() {
        return ResponseEntity.status(409).body("동일한 양조장에 같은 이름의 상품이 있습니다.");
    }
}
