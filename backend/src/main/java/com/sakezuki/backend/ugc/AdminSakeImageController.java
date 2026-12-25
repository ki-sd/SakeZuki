package com.sakezuki.backend.ugc;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(AdminSakeImageController.ROOT)
@RequiredArgsConstructor
class AdminSakeImageController {
    static final String ROOT = "/api/admin/sakes";
    private final AdminSakeImages images;
    private final AdminReviewAccess access;

    @GetMapping("/image-capability")
    boolean capability(@AuthenticationPrincipal Jwt jwt) {
        access.requireCurrent(actor(jwt));
        return images.available();
    }

    @GetMapping("/{sake}/image")
    AdminSakeImages.Current current(@AuthenticationPrincipal Jwt jwt, @PathVariable long sake) {
        return images.current(actor(jwt),sake);
    }

    @PostMapping(path="/{sake}/image/jobs",consumes=MediaType.APPLICATION_JSON_VALUE)
    AdminSakeImages.Job start(@AuthenticationPrincipal Jwt jwt,@PathVariable long sake,
                              @RequestHeader("Idempotency-Key") String key,HttpServletRequest request) throws IOException {
        return images.start(actor(jwt),sake,SubmissionErrors.uuid(key,422),UgcRequestJson.read(request,AdminSakeImages.Start.class));
    }

    @GetMapping("/{sake}/image/jobs/{id}/preview")
    ResponseEntity<byte[]> preview(@AuthenticationPrincipal Jwt jwt,@PathVariable long sake,@PathVariable UUID id) throws IOException {
        var result = images.preview(actor(jwt),sake,id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(result.media().mimeType()))
                .contentLength(result.bytes().length).body(result.bytes());
    }

    @PostMapping(path="/{sake}/image/jobs/{id}/approval",consumes=MediaType.APPLICATION_JSON_VALUE)
    AdminSakeImages.Job approve(@AuthenticationPrincipal Jwt jwt,@PathVariable long sake,@PathVariable UUID id,
                                HttpServletRequest request) throws IOException {
        return images.approve(actor(jwt),sake,id,UgcRequestJson.read(request,ImageApprovalService.Rights.class));
    }

    @PostMapping("/{sake}/image/jobs/{id}/retry")
    AdminSakeImages.Job retry(@AuthenticationPrincipal Jwt jwt,@PathVariable long sake,@PathVariable UUID id) throws IOException {
        return images.approve(actor(jwt),sake,id,null);
    }

    @DeleteMapping("/{sake}/image/jobs/{id}")
    ResponseEntity<Void> cancel(@AuthenticationPrincipal Jwt jwt,@PathVariable long sake,@PathVariable UUID id) throws IOException {
        images.cancel(actor(jwt),sake,id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path="/{sake}/image/remove",consumes=MediaType.APPLICATION_JSON_VALUE)
    AdminSakeImages.Job remove(@AuthenticationPrincipal Jwt jwt,@PathVariable long sake,
                               @RequestHeader("Idempotency-Key") String key,HttpServletRequest request) throws IOException {
        return images.remove(actor(jwt),sake,SubmissionErrors.uuid(key,422),UgcRequestJson.read(request,AdminSakeImages.Remove.class));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Void> storageFailure() {
        return ResponseEntity.status(503).build();
    }

    private static long actor(Jwt jwt) { return Long.parseLong(jwt.getSubject()); }
}
