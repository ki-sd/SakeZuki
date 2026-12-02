package com.sakezuki.tools.migration;

import com.sakezuki.imagecore.ImageStorage;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;

import java.util.concurrent.TimeUnit;

final class CatalogImagePilotMetrics implements ExecutionInterceptor {
    private static final class Attempt {
        int reads;
        int writes;
        int origin;
        final long started = System.nanoTime();
    }

    private final ThreadLocal<Attempt> attempts = new ThreadLocal<>();

    void begin() { attempts.set(new Attempt()); }

    void originAttempt() { attempts.get().origin++; }

    void operatingOriginAttempt() {
        originAttempt();
        System.out.println("origin-start " + System.nanoTime());
    }

    @Override
    public void beforeTransmission(Context.BeforeTransmission context, ExecutionAttributes attributes) {
        Attempt attempt = attempts.get();
        if (attempt == null) return;
        switch (context.httpRequest().method()) {
            case GET -> attempt.reads++;
            case PUT -> attempt.writes++;
            default -> { }
        }
    }

    void object(CatalogImageJobs.Job job, String role, ImageStorage.ObjectKey key, boolean created) {
        System.out.printf("pilot-object %s %d %s %s %s%n", job.run().id(), job.target().no(), role,
                key.value(), created ? "CREATED" : "REUSED");
    }

    void finish(CatalogImageJobs.Job job) {
        Attempt attempt = attempts.get();
        attempts.remove();
        System.out.printf("pilot-attempt %s %d %d %d %d %d %d%n", job.run().id(), job.target().no(), job.generation(),
                attempt.origin, attempt.reads, attempt.writes, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - attempt.started));
    }
}
