package com.reboot.repair;

import com.reboot.common.web.ApiErrors;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name="repair.jobs", matchIfMissing=true)
class Jobs {
    private final Outbox outbox;
    private final Recovery recovery;
    private final Signals signals;

    Jobs(Outbox outbox, Recovery recovery, Signals signals) {
        this.outbox = outbox;
        this.recovery = recovery;
        this.signals = signals;
    }

    @Scheduled(fixedDelayString="${repair.outbox.poll-ms:500}")
    void publish() {
        try (var ignored = MDC.putCloseable("requestId", ApiErrors.requestId())) {
            for (int i = 0; i < 20 && !Thread.currentThread().isInterrupted(); i++) {
                if (!outbox.publishOne()) break;
            }
        } catch (RuntimeException failure) {
            signals.event("outbox", "unavailable");
        }
    }

    @Scheduled(fixedDelayString="${repair.release.poll-ms:5000}")
    void recover() {
        try (var ignored = MDC.putCloseable("requestId", ApiErrors.requestId())) {
            recovery.run();
        } catch (RuntimeException failure) {
            signals.event("reservation", "unavailable");
        }
    }
}
