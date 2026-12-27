package com.bang9634.yasongmuseum.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables {@code @Scheduled} methods regardless of optional feature toggles such as
 * {@code file.cleanup.scheduler-enabled}, so housekeeping like login attempt cleanup always runs.
 */
@Configuration
@EnableScheduling
public class SchedulingConfig {
}
