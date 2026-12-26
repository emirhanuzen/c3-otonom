package com.otonomc3.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Registers the bingo (return energy) settings; the estimate lives in com.otonomc3.core.bingo.service. */
@Configuration
@EnableConfigurationProperties(BingoProperties.class)
public class BingoConfig {
}
