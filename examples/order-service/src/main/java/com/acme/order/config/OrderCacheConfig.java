package com.acme.order.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "order.cache.enabled", havingValue = "true")
public class OrderCacheConfig {
}
