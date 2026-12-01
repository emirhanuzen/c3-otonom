package com.otonomc3.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the mission flying settings (altitude frame, waypoint radius, L1 period, turn checks). */
@Configuration
@EnableConfigurationProperties(MissionProperties.class)
public class MissionConfig {
}
