package com.bang9634.yasongmuseum.common.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import lombok.RequiredArgsConstructor;

/**
 * Retries file deletions that failed or were interrupted, including rows left by a restart.
 * Disable with {@code file.cleanup.scheduler-enabled=false}.
 */
@Configuration
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "file.cleanup", name = "scheduler-enabled", havingValue = "true", matchIfMissing = true)
public class FileCleanupScheduler {

    private final PendingFileDeletions pendingFileDeletions;

    @Scheduled(initialDelayString = "${file.cleanup.initial-delay:PT1M}",
            fixedDelayString = "${file.cleanup.retry-interval:PT5M}")
    public void retryPendingDeletions() {
        pendingFileDeletions.processDue();
    }
}
