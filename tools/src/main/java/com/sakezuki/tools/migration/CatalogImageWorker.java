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

    static final class Stop {
        private final java.util.Set<String> reasons = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final java.nio.file.Path request;
        Stop(java.nio.file.Path request) { this.request = request; }
        void signal(String reason) { reasons.add(reason); }
        boolean stopped() {
            if (request != null && java.nio.file.Files.exists(request)) signal("STOP_REQUESTED");
            return !reasons.isEmpty();
        }
        java.util.Set<String> reasons() { return new java.util.TreeSet<>(reasons); }
    }
    private static final class Stopped extends IOException {}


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
                if (!process(job, null)) break;
            } finally {
                if (metrics != null) metrics.finish(job);
            }
        }
        return processed;
    }

    int executeFull(UUID run, CatalogImageJobs.Mode mode, int slots, Stop stop) throws Exception {
        if (slots < 1 || slots > 2) throw new IllegalArgumentException("invalid_worker_slots");
        UUID process = UUID.randomUUID();
        var nextProgress = new java.util.concurrent.atomic.AtomicLong(System.nanoTime());
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(slots)) {
            var workers = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int n = 0; n < slots; n++) {
                int slot = n + 1;
                workers.add(executor.submit(() -> {
                    int processed = 0;
                    try {
                        while (!stop.stopped() && !Thread.currentThread().isInterrupted()) {
                            var job = jobs.claim(run, mode, process, true, slots);
                            if (job == null) break;
                            if (stop.stopped()) break;
                            processed++;
                            if (metrics != null) metrics.begin();
                            System.out.printf("worker-start %d %d%n", slot, job.target().no());
                            try {
                                if (!process(job, stop)) break;
                            } finally {
                                if (metrics != null) metrics.finish(job);
                                System.out.printf("worker-idle %d %d%n", slot, job.target().no());
                            }
                            long now = System.nanoTime();
                            long next = nextProgress.get();
                            if (now - next >= 0 && nextProgress.compareAndSet(next, now + Duration.ofSeconds(15).toNanos()))
                                System.out.println("worker-progress " + CatalogImagePlan.JSON.writeValueAsString(jobs.status(run)));
                        }
                    } catch (Exception | Error failure) {
                        stop.signal("WORKER_" + failure.getClass().getSimpleName());
                        throw failure;
                    }
                    return processed;
                }));
            }
            int total = 0;
            Exception failure = null;
            for (var worker : workers) {
                try {
                    total += worker.get();
                } catch (java.util.concurrent.ExecutionException stopped) {
                    if (failure == null) failure = stopped;
                    else failure.addSuppressed(stopped);
                } catch (InterruptedException interrupted) {
                    stop.signal("INTERRUPTED");
                    executor.shutdownNow();
                    Thread.currentThread().interrupt();
                    throw interrupted;
                }
            }
            System.out.println("worker-stop " + String.join(",", stop.reasons()));
            if (failure != null) throw failure;
            return total;
        }
    }

    private static void requireRunning(Stop stop) throws Stopped {
        if (stop != null && stop.stopped()) throw new Stopped();
    }

    private ImageStorage.Readable guarded(ImageStorage.Readable storage, Stop stop, CatalogImageJobs.Job job) {
        if (stop == null) return storage;
        return new ImageStorage.Readable() {
            @Override
            public boolean createIfAbsent(ImageStorage.ObjectKey key, String contentType, String sha, byte[] bytes)
                    throws IOException {
                requireRunning(stop);
                if (!live(job)) throw new Stopped();
                requireRunning(stop);
                return storage.createIfAbsent(key, contentType, sha, bytes);
            }

            @Override
            public java.util.Optional<ImageStorage.ObjectInfo> read(ImageStorage.ObjectKey key, int limit)
                    throws IOException {
                requireRunning(stop);
                return storage.read(key, limit);
            }

            @Override
            public java.util.Optional<ImageStorage.Payload> readPayload(ImageStorage.ObjectKey key, int limit)
                    throws IOException {
                requireRunning(stop);
                return storage.readPayload(key, limit);
            }
        };
    }

    private boolean process(CatalogImageJobs.Job job, Stop stop) throws Exception {
        try {
            requireRunning(stop);
            jobs.preflight(job);
            var stage = guarded(staging, stop, job);
            var target = guarded(delivery, stop, job);
            var stored = jobs.stored(job);
            VerifiedImageStorage.Copy copy;
            try {
                copy = stored == null ? null : VerifiedImageStorage.readForCopy(stage, stored.key(), stored.media());
            } catch (ImageStorage.ObjectMissing missing) {
                copy = null;
            }
            if (copy == null) {
                var fetched = download.fetch(job, () -> (stop == null || !stop.stopped()) && live(job));
                if (fetched.media() == null) {
                    if (fetched.failure() == ImagePipeline.Status.APPROVAL_PENDING) {
                        if (stop != null && !stop.stopped()) stop.signal("LEASE_LOST");
                        return false;
                    }
                    if (stop != null) {
                        boolean local = fetched.failure() == ImagePipeline.Status.IMAGE_ABSENT
                                && !"source_http_410".equals(fetched.reason())
                                || fetched.failure() == ImagePipeline.Status.INVALID_IMAGE
                                || fetched.failure() == ImagePipeline.Status.TRANSFORM_FAILED;
                        if (!local) stop.signal(fetched.reason().toUpperCase(java.util.Locale.ROOT));
                        recordFailure(job, fetched.reason(), !local, false, !local, fetched.retryAfter(), true);
                        return local && !stop.stopped();
                    }
                    boolean restricted = fetched.failure() == ImagePipeline.Status.ACCESS_RESTRICTED;
                    boolean retry = fetched.failure() == ImagePipeline.Status.DOWNLOAD_FAILED
                            || fetched.failure() == ImagePipeline.Status.TRANSFORM_FAILED;
                    recordFailure(job, fetched.reason(), retry, false, restricted || retry, fetched.retryAfter(), false);
                    return metrics == null && fetched.retryAfter() == null;
                }
                requireRunning(stop);
                if (stop != null) jobs.renew(job);
                stored = jobs.intent(job, fetched.media());
                if (!jobs.isLive(job)) return false;
                boolean created = VerifiedImageStorage.store(stage, stored.key(), fetched.media().output());
                if (metrics != null) metrics.object(job, "STAGING", stored.key(), created);
                copy = VerifiedImageStorage.readForCopy(stage, stored.key(), stored.media());
            } else if (metrics != null) {
                metrics.object(job, "STAGING", stored.key(), false);
            }
            jobs.verified(job, stored, "STAGING");
            requireRunning(stop);
            if (stop != null) jobs.renew(job);
            if (!jobs.isLive(job)) {
                if (stop != null) stop.signal("LEASE_LOST");
                return false;
            }
            boolean created = VerifiedImageStorage.storeCopy(target, copy);
            if (metrics != null) metrics.object(job, "PRIVATE_DELIVERY", stored.key(), created);
            jobs.verified(job, stored, "DELIVERY");
            jobs.complete(job, stored, stop != null);
            return true;
        } catch (Stopped stopped) {
            if (stop != null && !stop.stopped()) stop.signal("LEASE_LOST");
            return false;
        } catch (CatalogImageJobs.LeaseLost lost) {
            if (stop != null) stop.signal("LEASE_LOST");
            return false;
        } catch (CatalogImageJobs.Changed changed) {
            if (stop != null) stop.signal(changed.getMessage());
            recordFailure(job, changed.getMessage(), false, true, false, null, stop != null);
        } catch (ImageFailure | ImageStorage.IntegrityMismatch | ImageStorage.ReadLimitExceeded invalid) {
            if (stop != null) stop.signal("OBJECT_INTEGRITY_FAILED");
            recordFailure(job, "OBJECT_INTEGRITY_FAILED", false, false, true, null, stop != null);
        } catch (IOException offline) {
            if (Thread.currentThread().isInterrupted()) return false;
            if (stop != null) stop.signal("OBJECT_IO_FAILED");
            recordFailure(job, "OBJECT_IO_FAILED", true, false, true, null, stop != null);
        }
        // A DB error leaves the current lease to expire, keeping the object intent recoverable.
        return stop == null && metrics == null;
    }

    private boolean live(CatalogImageJobs.Job job) {
        try {
            return !Thread.currentThread().isInterrupted() && jobs.isLive(job);
        } catch (SQLException failure) {
            return false;
        }
    }

    private void recordFailure(CatalogImageJobs.Job job, String reason, boolean retry, boolean excluded,
                               boolean blocked, Duration retryAfter, boolean parallel) throws Exception {
        long backoff = (1L << job.attempts()) * 5 + ThreadLocalRandom.current().nextInt(5);
        Duration delay = Duration.ofSeconds(backoff);
        if (retryAfter != null && retryAfter.compareTo(delay) > 0) delay = retryAfter;
        try {
            jobs.failure(job, reason.toUpperCase(java.util.Locale.ROOT), retry, excluded, blocked, delay, retryAfter, parallel);
        } catch (CatalogImageJobs.LeaseLost retired) {
            // A cancelled, replaced or expired worker may leave an unlinked object but cannot advance durable state.
        }
    }
}
