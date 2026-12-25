package com.sakezuki.backend.ugc;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;

import java.io.IOException;
import java.util.UUID;

@RestController
class ReviewImageController {
    static final String ADMIN = AdminReviewController.ROOT + "/{id}/review-image";
    private final ReviewImages images;

    private final AdminSakeImages catalogImages;

    ReviewImageController(ReviewImages images, AdminSakeImages catalogImages) {
        this.images = images;
        this.catalogImages = catalogImages;
    }

    // 기존 관리자 multipart 한도와 속도 제한을 공유한다. 헤더가 있으면 제보 조회 없이 작업 UUID만 검증한다.
    @PostMapping(path=ADMIN+"/uploads",headers="X-Image-Target=SAKE",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    AdminSakeImages.Job upload(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String key, @RequestPart("file") MultipartFile file,
            MultipartHttpServletRequest request) throws IOException {
        if (!id.equals(SubmissionErrors.uuid(key,422)) || request.getMultiFileMap().size()!=1
                || request.getFiles("file").size()!=1 || !request.getParameterMap().isEmpty())
            throw SubmissionInput.invalid("file");
        if (file.getSize()>SubmissionLimits.FILE_BYTES) throw SubmissionErrors.error(413,"이미지 용량을 줄여 주세요.");
        try (var data = file.getInputStream()) {
            return catalogImages.upload(actor(jwt),id,file.getOriginalFilename(),file.getContentType(),
                    data.readNBytes(SubmissionLimits.FILE_BYTES+1));
        }
    }

    @GetMapping({UgcController.ROOT+"/material-policy",AdminReviewController.ROOT+"/material-policy"})
    ReviewImagePolicy.Presentation policy() {
        return images.presentation();
    }

    @GetMapping(UgcController.ROOT+"/{id}/material-licenses")
    ReviewImages.OwnerLicenses licenses(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return images.ownerLicenses(actor(jwt),id);
    }

    @GetMapping(AdminReviewController.ROOT+"/image-rights/targets")
    java.util.List<ReviewImages.RightsTarget> targets(@AuthenticationPrincipal Jwt jwt,@RequestParam long sakeNo) {
        return images.rightsTargets(actor(jwt),sakeNo);
    }

    @GetMapping(ADMIN)
    ReviewImages.Current current(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id) {
        return images.current(actor(jwt),id);
    }

    @PostMapping(path=ADMIN+"/edits",consumes=MediaType.APPLICATION_JSON_VALUE)
    ReviewImages.Preview edit(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,
                              @RequestHeader("Idempotency-Key") String key,HttpServletRequest request) throws IOException {
        return images.stage(actor(jwt),id,SubmissionErrors.uuid(key,422),
                UgcRequestJson.read(request,ReviewImages.EditRequest.class),null,null);
    }

    @PostMapping(path=ADMIN+"/uploads",headers="!X-Image-Target",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    ReviewImages.Preview upload(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") String key,@RequestPart("file") MultipartFile file,
            @RequestPart("edit") String edit,MultipartHttpServletRequest request) throws IOException {
        if (request.getMultiFileMap().size()!=1 || request.getFiles("file").size()!=1
                || request.getParameterMap().keySet().stream().anyMatch(name -> !"edit".equals(name)))
            throw SubmissionInput.invalid("file/edit");
        if (file.getSize()>SubmissionLimits.FILE_BYTES) throw SubmissionErrors.error(413,"이미지 용량을 줄여 주세요.");
        try (var input=file.getInputStream()) {
            return images.stage(actor(jwt),id,SubmissionErrors.uuid(key,422),UgcRequestJson.read(edit,ReviewImages.EditRequest.class),
                    file.getContentType(),input.readNBytes(SubmissionLimits.FILE_BYTES+1));
        }
    }

    @GetMapping(ADMIN+"/edits/{asset}")
    ResponseEntity<byte[]> preview(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,@PathVariable UUID asset) throws IOException {
        var result=images.preview(actor(jwt),id,asset);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).contentLength(result.bytes().length)
                .header("X-Image-SHA256",result.media().sha256()).body(result.bytes());
    }

    @PostMapping(path=ADMIN+"/selection",consumes=MediaType.APPLICATION_JSON_VALUE)
    AdminReviewService.Receipt select(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,HttpServletRequest request) throws IOException {
        return images.select(actor(jwt),id,UgcRequestJson.read(request,ReviewImages.Choice.class));
    }

    @PostMapping(path=AdminReviewController.ROOT+"/image-rights/stop",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> stop(@AuthenticationPrincipal Jwt jwt,HttpServletRequest request) throws IOException {
        images.stop(actor(jwt),UgcRequestJson.read(request,ReviewImages.Stop.class));
        return ResponseEntity.noContent().build();
    }

    @PostMapping(path=UgcController.ROOT+"/{id}/material-licenses",consumes=MediaType.APPLICATION_JSON_VALUE)
    ReviewImageState.License accept(@AuthenticationPrincipal Jwt jwt,@PathVariable UUID id,HttpServletRequest request) throws IOException {
        return images.accept(actor(jwt),id,UgcRequestJson.read(request,ReviewImages.Consent.class));
    }

    private static long actor(Jwt jwt) { return Long.parseLong(jwt.getSubject()); }
}
