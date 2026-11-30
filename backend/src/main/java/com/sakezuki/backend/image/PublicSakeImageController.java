package com.sakezuki.backend.image;

import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.VerifiedImageStorage;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@RestController
public class PublicSakeImageController {
    private final ImageAssetRepository assets;
    private final ImageStores stores;
    private final ImageAssetService service;
    private final boolean privateEnabled;
    private final Semaphore deliveries = new Semaphore(4);

    PublicSakeImageController(ImageAssetRepository assets, ImageStores stores, ImageAssetService service,
                              @Value("${IMG03C_PRIVATE_IMAGES_ENABLED:false}") boolean privateEnabled) {
        this.assets = assets;
        this.stores = stores;
        this.service = service;
        this.privateEnabled = privateEnabled;
    }

    @GetMapping("/api/images/sakes/{sakeNo}/{asset}")
    public void image(@PathVariable("sakeNo") String number, @PathVariable("asset") String assetId, HttpServletResponse response) throws IOException {
        deliver(number, assetId, null, response);
    }

    @GetMapping("/api/user/catalog-images/{sakeNo}/{asset}")
    public void privateImage(@PathVariable("sakeNo") String number, @PathVariable("asset") String assetId,
                             @AuthenticationPrincipal Jwt principal, HttpServletResponse response) throws IOException {
        if (!privateEnabled || principal == null) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, "private, no-store");
            response.setStatus(HttpStatus.NOT_FOUND.value());
            return;
        }
        deliver(number, assetId, Long.valueOf(principal.getSubject()), response);
    }

    private void deliver(String number, String assetId, Long owner, HttpServletResponse response) throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, owner == null ? "no-store" : "private, no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        long sakeNo;
        UUID asset;
        try {
            sakeNo = Long.parseLong(number);
            asset = UUID.fromString(assetId);
            if (sakeNo <= 0 || !Long.toString(sakeNo).equals(number) || !asset.toString().equalsIgnoreCase(assetId)) {
                response.setStatus(HttpStatus.BAD_REQUEST.value());
                return;
            }
        } catch (IllegalArgumentException invalidPath) {
            response.setStatus(HttpStatus.BAD_REQUEST.value());
            return;
        }
        if (!deliveries.tryAcquire()) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "1");
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            return;
        }
        try {
            var candidate = lookup(sakeNo, asset, owner);
            if (candidate.isEmpty()) {
                response.setStatus(HttpStatus.NOT_FOUND.value());
                return;
            }
            var storage = stores.storage(owner == null ? ImageStores.Area.DELIVERY : ImageStores.Area.PRIVATE_DELIVERY);
            if (storage.isEmpty()) {
                response.setHeader("X-Image-Retry", "no");
                response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                return;
            }
            var image = candidate.get();
            byte[] bytes;
            try {
                bytes = VerifiedImageStorage.readVerified(storage.get(), new ImageStorage.ObjectKey(image.objectKey()), image.media());
            } catch (IOException failure) {
                service.reportPublicReadFailure(image, failure);
                if (ImageAssetService.definitiveDamage(failure) || failure instanceof ImageStorage.ObjectMissing)
                    response.setHeader("X-Image-Retry", "no");
                response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
                return;
            }
            // Recheck after I/O, including a concurrent replacement or revocation.
            var current = lookup(sakeNo, asset, owner);
            if (current.isEmpty() || current.get().linkId() != image.linkId()
                    || current.get().objectId() != image.objectId()
                    || (owner != null && current.get().generation() != image.generation())) {
                response.setStatus(HttpStatus.NOT_FOUND.value());
                return;
            }
            response.setContentType(image.media().mimeType());
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
        } finally {
            deliveries.release();
        }
    }

    private java.util.Optional<ImageAssetRepository.PublicImage> lookup(long sakeNo, UUID asset, Long owner) {
        return owner == null ? assets.publicImage(sakeNo, asset) : assets.privateImage(sakeNo, asset, owner);
    }
}
