package com.sakezuki.tools.migration;

import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.VerifiedImageStorage;
import com.sakezuki.tools.images.ImagePipeline;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

final class CatalogImageWorker {
    @FunctionalInterface interface Download {
        ImagePipeline.PersonalPreparation fetch(CatalogImageJobs.Job job, java.util.function.BooleanSupplier admitted);
    }

    private final CatalogImageJobs jobs;
    private final ImageStorage.Readable staging;
    private final ImageStorage.Readable delivery;
    private final Download download;
    private final CatalogImagePilotMetrics metrics;

    CatalogImageWorker(CatalogImageJobs jobs, ImageStorage.Readable staging, ImageStorage.Readable delivery, Download download) {
        this(jobs, staging, delivery, download, null);
    }

    CatalogImageWorker(CatalogImageJobs jobs, ImageStorage.Readable staging, ImageStorage.Readable delivery,
                       Download download, CatalogImagePilotMetrics metrics) {
        this.jobs = jobs;
        this.staging = staging;
        this.delivery = delivery;
        this.download = download;
        this.metrics = metrics;
    }

    int execute(UUID run, CatalogImageJobs.Mode mode, int limit) throws Exception {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("invalid_batch_limit");
        UUID worker = UUID.randomUUID();
        long start = System.nanoTime();
        int processed = 0;
        while (processed < limit && System.nanoTime() - start < Duration.ofMinutes(10).toNanos()
                && !Thread.currentThread().isInterrupted()) {
            var job = jobs.claim(run, mode, worker, metrics != null);
            if (job == null) break;
            processed++;
            if (metrics != null) metrics.begin();
            try {
                if (!process(job)) break;
            } finally {
                if (metrics != null) metrics.finish(job);
            }
        }
        return processed;
    }

    private boolean process(CatalogImageJobs.Job job) throws Exception {
        try {
            jobs.preflight(job);
            var stored = jobs.stored(job);
            VerifiedImageStorage.Copy copy;
            try {
                copy = stored == null ? null : VerifiedImageStorage.readForCopy(staging, stored.key(), stored.media());
            } catch (ImageStorage.ObjectMissing missing) {
                copy = null;
            }
            if (copy == null) {
                var fetched = download.fetch(job, () -> live(job));
                if (fetched.media() == null) {
                    if (fetched.failure() == ImagePipeline.Status.APPROVAL_PENDING) return false;
                    boolean restricted = fetched.failure() == ImagePipeline.Status.ACCESS_RESTRICTED;
                    boolean retry = fetched.failure() == ImagePipeline.Status.DOWNLOAD_FAILED
                            || fetched.failure() == ImagePipeline.Status.TRANSFORM_FAILED;
                    recordFailure(job, fetched.reason(), retry, false, restricted || retry, fetched.retryAfter());
                    return metrics == null && fetched.retryAfter() == null;
                }
                stored = jobs.intent(job, fetched.media());
                if (!jobs.isLive(job)) return false;
                boolean created = VerifiedImageStorage.store(staging, stored.key(), fetched.media().output());
                if (metrics != null) metrics.object(job, "STAGING", stored.key(), created);
                copy = VerifiedImageStorage.readForCopy(staging, stored.key(), stored.media());
            } else if (metrics != null) {
                metrics.object(job, "STAGING", stored.key(), false);
            }
            jobs.verified(job, stored, "STAGING");
            if (!jobs.isLive(job)) return false;
            boolean created = VerifiedImageStorage.storeCopy(delivery, copy);
            if (metrics != null) metrics.object(job, "PRIVATE_DELIVERY", stored.key(), created);
            jobs.verified(job, stored, "DELIVERY");
            jobs.complete(job, stored);
            return true;
        } catch (CatalogImageJobs.LeaseLost lost) {
            return false;
        } catch (CatalogImageJobs.Changed changed) {
            recordFailure(job, changed.getMessage(), false, true, false, null);
        } catch (ImageFailure | ImageStorage.IntegrityMismatch | ImageStorage.ReadLimitExceeded invalid) {
            recordFailure(job, "OBJECT_INTEGRITY_FAILED", false, false, true, null);
        } catch (IOException offline) {
            if (Thread.currentThread().isInterrupted()) return false;
            recordFailure(job, "OBJECT_IO_FAILED", true, false, true, null);
        }
        // A DB error leaves the current lease to expire, keeping the object intent recoverable.
        return metrics == null;
    }

    private boolean live(CatalogImageJobs.Job job) {
        try {
            return !Thread.currentThread().isInterrupted() && jobs.isLive(job);
        } catch (SQLException failure) {
            return false;
        }
    }

    private void recordFailure(CatalogImageJobs.Job job, String reason, boolean retry, boolean excluded,
                               boolean blocked, Duration retryAfter) throws Exception {
        long backoff = (1L << job.attempts()) * 5 + ThreadLocalRandom.current().nextInt(5);
        Duration delay = Duration.ofSeconds(backoff);
        if (retryAfter != null && retryAfter.compareTo(delay) > 0) delay = retryAfter;
        try {
            jobs.failure(job, reason.toUpperCase(java.util.Locale.ROOT), retry, excluded, blocked, delay, retryAfter);
        } catch (CatalogImageJobs.LeaseLost retired) {
            // A cancelled, replaced or expired worker may leave an unlinked object but cannot advance durable state.
        }
    }
}
