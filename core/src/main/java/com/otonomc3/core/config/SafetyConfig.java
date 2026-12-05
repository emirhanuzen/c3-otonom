package com.otonomc3.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the safety settings; the automatic RTL lives in com.otonomc3.core.alarm.service. */
@Configuration
@EnableConfigurationProperties(SafetyProperties.class)
public class SafetyConfig {
}
