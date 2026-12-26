package com.otonomc3.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the GPS spoofing detection settings; the detection lives in com.otonomc3.core.spoofing. */
@Configuration
@EnableConfigurationProperties(GpsSpoofingProperties.class)
public class GpsSpoofingConfig {
}
