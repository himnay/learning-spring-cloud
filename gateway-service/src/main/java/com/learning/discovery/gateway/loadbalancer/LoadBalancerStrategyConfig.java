package com.learning.discovery.gateway.loadbalancer;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.loadbalancer.annotation.LoadBalancerClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// Every lb:// service gets its load balancer from StrategyLoadBalancerClientConfig, which looks the
// strategy up in app.loadbalancer.strategies. The tracker and filter live here, in the main context,
// because they are shared by all services; the per-service contexts see them as parent beans.
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LoadBalancerStrategyProperties.class)
@LoadBalancerClients(defaultConfiguration = StrategyLoadBalancerClientConfig.class)
class LoadBalancerStrategyConfig {

    @Bean
    InFlightRequestTracker inFlightRequestTracker() {
        return new InFlightRequestTracker();
    }

    @Bean
    InFlightTrackingFilter inFlightTrackingFilter(InFlightRequestTracker inFlightRequestTracker) {
        return new InFlightTrackingFilter(inFlightRequestTracker);
    }
}
