package com.learning.discovery.gateway.loadbalancer;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.Map;

/**
 * Load-balancing strategy per service ID, from app.loadbalancer.strategies in application.yml.
 * Keys are matched case-insensitively (routes say lb://USER-SERVICE, the YAML says user-service);
 * a service without an entry gets round robin, Spring Cloud LoadBalancer's own default.
 */
@ConfigurationProperties("app.loadbalancer")
record LoadBalancerStrategyProperties(@DefaultValue Map<String, LoadBalancerStrategy> strategies) {

    LoadBalancerStrategy strategyFor(String serviceId) {
        return strategies.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(serviceId))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(LoadBalancerStrategy.ROUND_ROBIN);
    }
}
