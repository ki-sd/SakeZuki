package com.sakezuki.backend.auth.withdrawal;

import com.sakezuki.backend.image.ImageErasureFence;
import com.sakezuki.backend.image.ImageStores;
import com.sakezuki.imagecore.ImageStorage;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
class WithdrawalWorker {
    private final WithdrawalPolicy policy;
    private final WithdrawalQueue queue;
    private final WithdrawalCleanup cleanup;
    private final InitialBenefit benefit;
    private final ImageStores stores;
    private final ImageErasureFence fence;

    @Scheduled(scheduler = "withdrawalScheduler", fixedDelayString = "${member-cleanup.poll-ms:5000}",
            initialDelayString = "${member-cleanup.poll-ms:5000}")
    void run() {
        if (!policy.enabled()) return;
        for (int i = 0; i < 8 && !Thread.currentThread().isInterrupted(); i++) {
            WithdrawalQueue.Lease work;
            try {
                work = queue.claim();
            } catch (org.springframework.dao.PessimisticLockingFailureException busy) {
                return;
            }
            if (work == null) return;
            process(work);
        }
    }

    void process(WithdrawalQueue.Lease work) {
        try {
            var object = cleanup.step(work);
            if (object != null) erase(work, object);
        } catch (IOException | com.sakezuki.imagecore.ImageFailure failure) {
            queue.retry(work, "OBJECT_IO");
        } catch (RuntimeException failure) {
            queue.retry(work, "CLEANUP_INVARIANT");
            log.warn("Withdrawal cleanup paused: stage={}, category={}", work.stage(), failure.getClass().getSimpleName());
        }
    }

    private void erase(WithdrawalQueue.Lease work, WithdrawalAssets.ObjectWork object)
            throws IOException, com.sakezuki.imagecore.ImageFailure {
        fence.transfer(object.asset(), () -> {
            if (!cleanup.validateObject(work, object)) return null;
            // 영속 봉인 커밋 뒤에만 외부 삭제를 호출한다. 응답 유실 시 같은 키를 재시도한다.
            stores.erase(ImageStores.Area.valueOf(object.area()), new ImageStorage.ObjectKey(object.key()));
            cleanup.objectErased(work, object);
            return null;
        });
    }

    @Scheduled(scheduler = "withdrawalScheduler", fixedDelay = 60000, initialDelay = 60000)
    void maintenance() {
        if (policy.enabled()) queue.maintenance();
        if (policy.benefitEnabled() || policy.enabled()) benefit.expire(queue.now());
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    static class Schedule {
        @org.springframework.context.annotation.Bean(defaultCandidate = false)
        org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler withdrawalScheduler() {
            var scheduler = new org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler();
            scheduler.setPoolSize(1);
            scheduler.setThreadNamePrefix("withdrawal-");
            scheduler.setWaitForTasksToCompleteOnShutdown(true);
            scheduler.setAwaitTerminationSeconds(5);
            return scheduler;
        }
    }
}
