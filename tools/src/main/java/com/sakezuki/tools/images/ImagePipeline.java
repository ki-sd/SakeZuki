package com.sakezuki.tools.images;

import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.imagecore.VerifiedImageStorage;

import java.io.IOException;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;

public final class ImagePipeline {
    public enum Status {
        APPROVAL_PENDING, RIGHTS_UNCONFIRMED, RIGHTS_DENIED, IMAGE_ABSENT, INVALID_SOURCE,
        DOWNLOAD_FAILED, ACCESS_RESTRICTED, INVALID_IMAGE, TRANSFORM_FAILED, STORAGE_FAILED, STORED_VERIFIED
    }

    public record Media(String mimeType, int byteLength, int width, int height, String sha256) {
        private static Media from(ImageTransform.Info info) {
            return new Media(info.mimeType(), info.byteLength(), info.width(), info.height(), info.sha256());
        }
    }

    public record Asset(URI sourceImageUrl, URI finalImageUrl, String mappingEvidenceRef, String rightsEvidenceRef,
                        String transformVersion, Media original, Media transformed,
                        ImageStorage.ObjectKey objectKey, boolean newlyCreated) {}
    public record Result(Status status, String reason, Duration retryAfter, Asset asset) {}

    static final class Failure extends Exception {
        final Status status;
        final Duration retryAfter;

        Failure(Status status, String reason) {
            this(status, reason, null);
        }

        Failure(Status status, String reason, Duration retryAfter) {
            super(reason);
            this.status = status;
            this.retryAfter = retryAfter;
        }
    }

    private final ImageApproval.Authority authority;
    private final SecureImageDownload download;
    private final ImageStorage storage;
    private final Clock clock;
    private final Set<String> placeholderHashes;

    public ImagePipeline(ImageApproval.Authority authority, SecureImageDownload download, ImageStorage storage,
                         Clock clock, Set<String> placeholderHashes) {
        this.authority = authority;
        this.download = download;
        this.storage = storage;
        this.clock = clock;
        this.placeholderHashes = Set.copyOf(placeholderHashes);
    }

    public Result process(ImageApproval.Request request) {
        return process(request, null);
    }

    /** External Guide entry point. Candidate derivation is independent from authorization at each width. */
    public Result processGuide(ImageApproval.Mapping mapping, URI legacy, String rightsEvidenceRef) {
        if (mapping == null || !"SAKE_GUIDE".equals(mapping.sourceSystem()))
            return new Result(Status.APPROVAL_PENDING, "guide_mapping_required", null, null);
        GuideImageUrls.Candidates candidates;
        try {
            candidates = GuideImageUrls.candidates(legacy, mapping.sourceId());
        } catch (IllegalArgumentException ex) {
            return new Result(Status.INVALID_SOURCE, ex.getMessage(), null, null);
        }
        var first = process(new ImageApproval.Request(mapping, candidates.preferred(), rightsEvidenceRef), candidates.fallback());
        if (!allowsWidthFallback(first.status(), first.reason())) return first;
        return process(new ImageApproval.Request(mapping, candidates.fallback(), rightsEvidenceRef), candidates.preferred());
    }

    private static boolean allowsWidthFallback(Status status, String reason) {
        if (status == Status.IMAGE_ABSENT) return reason.equals("source_http_404");
        return status == Status.INVALID_IMAGE && !Set.of("download_byte_limit", "image_resolution_limit",
                "animated_webp", "animated_png", "encoded_http_body").contains(reason);
    }

    public record Prepared(URI requested, URI resolved, ImageTransform.Output output) {}
    public record PersonalPreparation(Prepared media, Status failure, String reason, Duration retryAfter) {}

    /** The caller must admit each width from its independent persisted personal-run approval. */
    public static PersonalPreparation preparePersonal(SecureImageDownload download, GuideImageUrls.Candidates candidates,
                                                       boolean allowFallback, java.util.function.BooleanSupplier admitted) {
        var first = prepare(download, candidates.preferred(), admitted);
        if (first.media() != null || !allowFallback || !allowsWidthFallback(first.failure(), first.reason()))
            return first;
        return prepare(download, candidates.fallback(), admitted);
    }

    private static PersonalPreparation prepare(SecureImageDownload download, URI url,
                                                java.util.function.BooleanSupplier admitted) {
        try {
            var source = download.download(url, Set.of(url), true, admitted);
            return new PersonalPreparation(convertPersonal(url, source, admitted), null, null, null);
        } catch (Failure ex) {
            return new PersonalPreparation(null, ex.status, ex.getMessage(), ex.retryAfter);
        } catch (ImageFailure ex) {
            return new PersonalPreparation(null, Status.valueOf(ex.category().name()), ex.getMessage(), null);
        }
    }

    // Keep image decoding and its peak memory serial while I/O remains concurrent.
    private static synchronized Prepared convertPersonal(URI url, SecureImageDownload.Download source,
                                                          java.util.function.BooleanSupplier admitted)
            throws Failure, ImageFailure {
        if (!admitted.getAsBoolean())
            throw new Failure(Status.APPROVAL_PENDING, "lease_no_longer_active");
        return new Prepared(url, source.finalUrl(),
                ImageTransform.convertExternal(source.contentType(), source.bytes(), Set.of()));
    }

    private Result process(ImageApproval.Request request, URI otherWidth) {
        boolean guideInput = otherWidth != null;
        boolean checkingStorage = false;
        try {
            var grant = ImageApproval.require(request, authority, clock.instant());
            var permittedUrls = grant.permittedUrls();
            if (guideInput) {
                // A redirect cannot perform the alternative request ahead of its independently approved step.
                permittedUrls = permittedUrls.stream()
                        .filter(uri -> !sameGuidePath(uri, otherWidth))
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
            }
            var source = download.download(request.sourceImageUrl(), permittedUrls, guideInput);
            var converted = guideInput ? ImageTransform.convertExternal(source.contentType(), source.bytes(), placeholderHashes)
                    : ImageTransform.convert(source.contentType(), source.bytes(), placeholderHashes);
            // Re-check the trusted grant immediately before creating or confirming an object.
            grant = ImageApproval.require(request, authority, clock.instant());
            if (!grant.permittedUrls().contains(source.finalUrl())) {
                throw new Failure(Status.RIGHTS_UNCONFIRMED, "final_url_outside_current_grant");
            }
            var media = converted.transformed();
            checkingStorage = true;
            var key = ImageStorage.ObjectKey.forImage(request.mapping().no(), converted.version(), media);
            boolean created = VerifiedImageStorage.store(storage, key, converted);
            return new Result(Status.STORED_VERIFIED, "stored_object_verified", null,
                    new Asset(request.sourceImageUrl(), source.finalUrl(), request.mapping().evidenceRef(),
                            request.rightsEvidenceRef(), converted.version(), Media.from(converted.original()),
                            Media.from(media), key, created));
        } catch (Failure ex) {
            return new Result(ex.status, ex.getMessage(), ex.retryAfter, null);
        } catch (ImageFailure ex) {
            Status status = switch (ex.category()) {
                case IMAGE_ABSENT -> Status.IMAGE_ABSENT;
                case INVALID_IMAGE -> checkingStorage && guideInput ? Status.STORAGE_FAILED : Status.INVALID_IMAGE;
                case TRANSFORM_FAILED -> Status.TRANSFORM_FAILED;
                case STORAGE_FAILED -> Status.STORAGE_FAILED;
            };
            return new Result(status, ex.getMessage(), null, null);
        } catch (IOException ex) {
            return new Result(Status.STORAGE_FAILED, "storage_io_failure", null, null);
        }
    }

    private static boolean sameGuidePath(URI url, URI otherWidth) {
        return otherWidth.getHost().equalsIgnoreCase(url.getHost()) && otherWidth.getRawPath().equals(url.getRawPath());
    }
}
