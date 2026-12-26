package com.otonomc3.core.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables {@code @Scheduled} methods, such as the periodic telemetry summary.
 *
 * <p>otonom.scheduling.enabled=false turns them all off. The tests do so: a job running on
 * its own thread would otherwise call the beans (and the Mockito mocks) a test is stubbing or
 * verifying; a test of a job calls its method directly.
 */
@Configuration
@ConditionalOnProperty(name = "otonom.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@EnableScheduling
public class SchedulingConfig {
}
