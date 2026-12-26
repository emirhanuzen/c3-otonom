package com.otonomc3.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the collision warning settings; the computation lives in com.otonomc3.core.conflict. */
@Configuration
@EnableConfigurationProperties(ConflictProperties.class)
public class ConflictConfig {
}
