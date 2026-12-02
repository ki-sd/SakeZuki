package com.sakezuki.tools.migration;

import com.sakezuki.imagecore.ImageStorage;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class CatalogImagePilotMetrics implements ExecutionInterceptor {
    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicInteger writes = new AtomicInteger();
    private int origin;
    private long started;

    void begin() {
        origin = 0;
        reads.set(0);
        writes.set(0);
        started = System.nanoTime();
    }

    void originAttempt() { origin++; }

    @Override
    public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
        switch (context.httpRequest().method()) {
            case GET -> reads.incrementAndGet();
            case PUT -> writes.incrementAndGet();
            default -> { }
        }
    }

    void object(CatalogImageJobs.Job job, String role, ImageStorage.ObjectKey key, boolean created) {
        System.out.printf("pilot-object %s %d %s %s %s%n", job.run().id(), job.target().no(), role,
                key.value(), created ? "CREATED" : "REUSED");
    }

    void finish(CatalogImageJobs.Job job) {
        System.out.printf("pilot-attempt %s %d %d %d %d %d %d%n", job.run().id(), job.target().no(), job.generation(),
                origin, reads.get(), writes.get(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }
}
