package com.sakezuki.backend.image;

import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.imagecore.VerifiedImageStorage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Service
public class ImageAssetService {
    public enum Source { SAKE_GUIDE, USER_SUBMISSION, ADMIN, BREWERY_OFFICIAL }

    public static final class QuarantinedImageException extends IllegalStateException {
        QuarantinedImageException() { super("image object requires investigation"); }
    }

    public record ObjectVersion(long id, long attempt) {}
    public record Promotion(long grant, ObjectVersion staging, Runnable fence, java.util.function.LongConsumer intent) {}

    public static final class PromotionRejected extends IllegalStateException {
        private final String code;

        PromotionRejected(String code) {
            super(code);
            this.code = code;
        }

        public String code() { return code; }
    }

    public static final class PromotionIo extends IOException {
        private final String code;
        private final boolean retryable;

        PromotionIo(String code, boolean retryable, Exception cause) {
            super(code, cause);
            this.code = code;
            this.retryable = retryable;
        }

        public String code() { return code; }
        public boolean retryable() { return retryable; }
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ImageAssetService.class);

    private final ImageAssetRepository assets;
    private final ImageStores stores;
    private final TransactionTemplate transaction;
    private final Semaphore processing = new Semaphore(1);

    public ImageAssetService(ImageAssetRepository assets, ImageStores stores, PlatformTransactionManager manager) {
        this.assets = assets;
        this.stores = stores;
        transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    // The caller supplies a durable asset ID for retries and a server-owned evidence reference.
    public void stage(UUID id, Source source, String evidence, String mime, byte[] bytes) throws IOException, ImageFailure {
        try (var permit = admit()) {
            permit.stage(id, source, evidence, mime, bytes);
        }
    }

    public Processing admit() throws IOException {
        enterProcessing();
        return new Processing();
    }

    public final class Processing implements AutoCloseable {
        private boolean closed;

        private Processing() {}

        public void stage(UUID id, Source source, String evidence, String mime, byte[] bytes)
                throws IOException, ImageFailure {
            requireOpen();
            Objects.requireNonNull(id);
            requireRef(evidence, 500);
            var storage = storage(ImageStores.Area.STAGING);
            var output = ImageTransform.convert(mime, bytes, Set.of());
            var asset = new ImageAssetRepository.Asset(source.name(), evidence, output.original(),
                    output.transformed(), ImageTransform.VERSION);
            assets.transfer(id, () -> {
                var work = transaction.execute(status -> {
                    if (source == Source.USER_SUBMISSION && assets.coordinateErasure()) assets.verifySubmissionOwner(id);
                    assets.ensureAsset(id, asset);
                    return prepare(id, ImageStores.Area.STAGING, asset);
                });
                execute(work, () -> VerifiedImageStorage.store(storage, work.key(), output));
                return null;
            });
        }

        public void stageCatalog(UUID id, UUID root, ImageTransform.Output output, Runnable fence)
                throws IOException, ImageFailure {
            stageCatalog(id, root, "submission-review:" + id, output, fence);
        }

        public void stageCatalog(UUID id, UUID root, String evidence, ImageTransform.Output output, Runnable fence)
                throws IOException, ImageFailure {
            requireOpen();
            requireRef(evidence, 500);
            var storage = storage(ImageStores.Area.STAGING);
            var asset = new ImageAssetRepository.Asset(Source.ADMIN.name(), evidence,
                    output.original(), output.transformed(), output.version());
            assets.transfer(id, () -> {
                var work = transaction.execute(status -> {
                    fence.run();
                    assets.ensureAsset(id, asset);
                    assets.bindReviewRoot(id, root);
                    return prepare(id, ImageStores.Area.STAGING, asset);
                });
                execute(work, () -> VerifiedImageStorage.store(storage, work.key(), output));
                return null;
            });
        }

        public ObjectVersion promote(UUID id, Promotion promotion) throws IOException {
            requireOpen();
            try {
                return assets.transfer(id, () -> promoteSubmission(id,promotion));
            } catch (ImageFailure impossible) {
                throw new IOException("Image transfer failed");
            }
        }

        private void requireOpen() {
            requireOutsideTransaction();
            if (closed) throw new IllegalStateException("image processing permit closed");
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                processing.release();
            }
        }
    }

    public record StagedImage(ImageTransform.Info media, byte[] bytes) {}

    public StagedImage readSubmissionStaging(UUID id) throws IOException {
        requireOutsideTransaction();
        var work = transaction.execute(status -> {
            var asset = assets.lockAsset(id);
            var current = existing(id, ImageStores.Area.STAGING, asset);
            if (!assets.verifiedStaging(id, current.object().id(), current.object().attempt())) {
                throw new PromotionRejected("STAGING_CHANGED");
            }
            return current;
        });
        var bytes = VerifiedImageStorage.readVerified(storage(ImageStores.Area.STAGING), work.key(), work.media());
        if (!assets.verifiedStaging(id, work.object().id(), work.object().attempt())) {
            throw new PromotionRejected("STAGING_CHANGED");
        }
        return new StagedImage(work.media(), bytes);
    }

    // Copies the staged transformed bytes without re-encoding. Publication is a separate DB operation.
    public void prepareDelivery(UUID id) throws IOException, ImageFailure {
        enterProcessing();
        try {
            var staging = storage(ImageStores.Area.STAGING);
            var delivery = storage(ImageStores.Area.DELIVERY);
            var source = transaction.execute(status -> {
                var asset = assets.lockAsset(id);
                assets.requireGrant(id);
                var staged = existing(id, ImageStores.Area.STAGING, asset);
                if (!"VERIFIED".equals(staged.object().state())) {
                    throw new IllegalStateException("verified staging object required");
                }
                return staged;
            });
            VerifiedImageStorage.Copy copy;
            try {
                copy = VerifiedImageStorage.readForCopy(staging, source.key(), source.media());
            } catch (IOException | ImageFailure failure) {
                recordFailure(source, failure);
                throw failure;
            }
            var destination = transaction.execute(status -> {
                var asset = assets.lockAsset(id);
                assets.requireGrant(id);
                return prepare(id, ImageStores.Area.DELIVERY, asset);
            });
            execute(destination, () -> VerifiedImageStorage.storeCopy(delivery, copy));
        } finally {
            processing.release();
        }
    }

    private ObjectVersion promoteSubmission(UUID id, Promotion promotion) throws IOException {
        var staging = stores.storage(ImageStores.Area.STAGING)
                .orElseThrow(() -> new PromotionIo("STORAGE_UNCONFIGURED",true,null));
        var delivery = stores.storage(ImageStores.Area.DELIVERY)
                .orElseThrow(() -> new PromotionIo("STORAGE_UNCONFIGURED",true,null));
        var source = transaction.execute(status -> {
            promotion.fence().run();
            var asset = lockValidPromotion(id,promotion);
            return existing(id,ImageStores.Area.STAGING,asset);
        });
        VerifiedImageStorage.Copy copy;
        try {
            copy = VerifiedImageStorage.readForCopy(staging,source.key(),source.media());
        } catch (IOException | ImageFailure failure) {
            throw promotionFailure(id,promotion,source,"STAGING",failure);
        }
        var destination = transaction.execute(status -> {
            promotion.fence().run();
            var work = prepare(id,ImageStores.Area.DELIVERY,lockValidPromotion(id,promotion));
            promotion.intent().accept(work.object().id());
            return work;
        });
        try {
            VerifiedImageStorage.storeCopy(new DeliveryTransport(delivery),copy);
        } catch (IOException | ImageFailure failure) {
            throw promotionFailure(id,promotion,destination,"DELIVERY",failure);
        }
        return transaction.execute(status -> {
            promotion.fence().run();
            lockValidPromotion(id,promotion);
            if (!assets.verified(destination.object(),destination.media())) {
                throw new PromotionRejected("DELIVERY_CHANGED");
            }
            return new ObjectVersion(destination.object().id(),destination.object().attempt()+1);
        });
    }

    private PromotionIo promotionFailure(UUID id, Promotion promotion, Work work, String area, Exception failure) {
        Exception cause = failure instanceof DeliveryTransportFailure transfer ? transfer.original : failure;
        boolean missing = cause instanceof ImageStorage.ObjectMissing;
        boolean damaged = definitiveDamage(cause);
        if (missing || damaged || !"VERIFIED".equals(work.object().state())) {
            transaction.executeWithoutResult(status -> {
                promotion.fence().run();
                assets.lockAsset(id);
                if (!assets.hasGrant(id,promotion.grant())) throw new PromotionRejected("RIGHTS_CHANGED");
                var object = work.object();
                assets.failed(object.id(),object.attempt(),object.state(),damaged,failureCode(damaged,missing));
            });
        }
        String phase = failure instanceof DeliveryTransportFailure transfer ? transfer.phase : area;
        return new PromotionIo(damaged ? area+"_DAMAGED" : missing ? area+"_MISSING" : phase+"_IO",
                !damaged && !(missing && "STAGING".equals(area)),failure);
    }

    private record DeliveryTransport(ImageStorage store) implements ImageStorage {
        @Override
        public Optional<ObjectInfo> read(ObjectKey key, int max) throws IOException {
            try {
                return store.read(key,max);
            } catch (IOException failure) {
                throw new DeliveryTransportFailure("DELIVERY_GET",failure);
            }
        }

        @Override
        public boolean createIfAbsent(ObjectKey key, String mime, String hash, byte[] bytes) throws IOException {
            try {
                return store.createIfAbsent(key,mime,hash,bytes);
            } catch (IOException failure) {
                throw new DeliveryTransportFailure("DELIVERY_PUT",failure);
            }
        }
    }

    private static final class DeliveryTransportFailure extends IOException {
        private final String phase;
        private final IOException original;

        DeliveryTransportFailure(String phase, IOException original) {
            super(phase,original);
            this.phase = phase;
            this.original = original;
        }
    }

    private ImageAssetRepository.Asset lockValidPromotion(UUID id, Promotion promotion) {
        var asset = assets.lockAsset(id);
        if (!assets.hasGrant(id,promotion.grant())) throw new PromotionRejected("RIGHTS_CHANGED");
        var staging = assets.object(id,ImageStores.Area.STAGING);
        if (staging.id()!=promotion.staging().id() || staging.attempt()!=promotion.staging().attempt()
                || !assets.verifiedStaging(id,staging.id(),staging.attempt())) {
            throw new PromotionRejected("STAGING_CHANGED");
        }
        return asset;
    }

    // The caller holds the job lock and V9; asset and object locks survive until the publication transaction commits.
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void requirePrepared(UUID id, Promotion promotion, ObjectVersion delivery) {
        var asset = lockValidPromotion(id,promotion);
        var current = existing(id,ImageStores.Area.DELIVERY,asset).object();
        if (current.id()!=delivery.id() || current.attempt()!=delivery.attempt() || !"VERIFIED".equals(current.state())) {
            throw new PromotionRejected("DELIVERY_CHANGED");
        }
    }

    // A trusted operator may revalidate restored content. This path never puts or deletes an object.
    public void revalidate(UUID id, ImageStores.Area area) throws IOException, ImageFailure {
        enterProcessing();
        try {
            var storage = storage(area);
            var work = transaction.execute(status -> {
                var asset = area == ImageStores.Area.DELIVERY ? assets.lockRetainedAsset(id) : assets.lockAsset(id);
                if (area == ImageStores.Area.DELIVERY) assets.requireGrant(id);
                var original = existing(id, area, asset);
                if (!"PERMANENT_FAILURE".equals(original.object().state())) {
                    throw new IllegalStateException("quarantined object required");
                }
                return new Work(assets.begin(original.object(), true), original.key(), original.media());
            });
            execute(work, () -> VerifiedImageStorage.readForCopy(storage, work.key(), work.media()));
        } finally {
            processing.release();
        }
    }

    private Work prepare(UUID id, ImageStores.Area area, ImageAssetRepository.Asset asset) {
        var key = ImageStorage.ObjectKey.forAsset(id, asset.version(), asset.transformed());
        assets.ensureObject(id, area, key.value(), asset.version());
        var work = existing(id, area, asset);
        if ("PERMANENT_FAILURE".equals(work.object().state())) {
            throw new QuarantinedImageException();
        }
        return new Work(assets.begin(work.object(), false), work.key(), work.media());
    }

    private Work existing(UUID id, ImageStores.Area area, ImageAssetRepository.Asset asset) {
        var key = ImageStorage.ObjectKey.forAsset(id, asset.version(), asset.transformed());
        var object = assets.object(id, area);
        if (!object.key().equals(key.value()) || !object.version().equals(asset.version())) {
            throw new IllegalStateException("image object intent conflict");
        }
        return new Work(object, key, asset.transformed());
    }

    private void execute(Work work, Transfer transfer) throws IOException, ImageFailure {
        try {
            transfer.run();
        } catch (IOException | ImageFailure failure) {
            recordFailure(work, failure);
            throw failure;
        }
        if (!Boolean.TRUE.equals(transaction.execute(status -> assets.verified(work.object(), work.media())))) {
            throw new IOException("image object attempt superseded");
        }
    }

    private void recordFailure(Work work, Exception failure) {
        var object = work.object();
        if ("PERMANENT_FAILURE".equals(object.state())) return;
        boolean integrity = definitiveDamage(failure);
        boolean missing = failure instanceof ImageStorage.ObjectMissing;
        if ("VERIFIED".equals(object.state()) && !integrity && !missing) return;
        try {
            transaction.executeWithoutResult(status -> assets.failed(object.id(), object.attempt(), object.state(),
                    integrity, failureCode(integrity, missing)));
        } catch (RuntimeException updateFailure) {
            failure.addSuppressed(updateFailure);
        }
    }

    void reportPublicReadFailure(ImageAssetRepository.PublicImage image, IOException failure) {
        reportVerifiedReadFailure(image.objectId(), image.generation(), failure);
    }

    public void reportVerifiedReadFailure(long objectId, long generation, IOException failure) {
        boolean integrity = definitiveDamage(failure);
        boolean missing = failure instanceof ImageStorage.ObjectMissing;
        if (integrity || missing) {
            try {
                assets.failed(objectId, generation, "VERIFIED", integrity, failureCode(integrity, missing));
            } catch (RuntimeException updateFailure) {
                log.warn(
                        "Image read state update failed: storage={}, database={}",
                        failure.getClass().getSimpleName(), updateFailure.getClass().getSimpleName());
            }
        }
    }

    static boolean definitiveDamage(Exception failure) {
        return failure instanceof ImageStorage.IntegrityMismatch || failure instanceof ImageStorage.ReadLimitExceeded
                || failure instanceof ImageFailure imageFailure && (imageFailure.category() == ImageFailure.Category.INVALID_IMAGE
                || imageFailure.category() == ImageFailure.Category.STORAGE_FAILED);
    }

    private static String failureCode(boolean integrity, boolean missing) {
        if (integrity) return "integrity_or_payload_invalid";
        return missing ? "object_missing" : "storage_unavailable";
    }

    private ImageStorage.Readable storage(ImageStores.Area area) throws IOException {
        return stores.storage(area).orElseThrow(() -> new IOException("image storage not configured"));
    }

    private void enterProcessing() throws IOException {
        requireOutsideTransaction();
        if (!processing.tryAcquire()) throw new IOException("image processing busy");
    }

    private static void requireOutsideTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("image storage requests must run outside database transactions");
        }
    }

    static void requireRef(String reference, int maxLength) {
        if (reference == null || reference.isBlank() || reference.codePointCount(0,reference.length()) > maxLength
                || reference.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("invalid image evidence or actor reference");
        }
    }

    private record Work(ImageAssetRepository.Stored object, ImageStorage.ObjectKey key, ImageTransform.Info media) {}

    @FunctionalInterface
    private interface Transfer {
        void run() throws IOException, ImageFailure;
    }
}
