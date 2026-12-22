package com.learning.discovery.gateway.loadbalancer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.core.RandomLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ReactorLoadBalancer;
import org.springframework.cloud.loadbalancer.core.RoundRobinLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Builds the load balancer for one service. Spring Cloud LoadBalancer creates a child application
 * context per service ID and loads this class into each of them, so the bean method below runs once
 * per service and replaces the default round-robin bean (which is @ConditionalOnMissingBean).
 *
 * <p>Deliberately not annotated with @Configuration: component scanning must not pick it up, or the
 * bean would land in the main context instead of the per-service ones.
 */
public class StrategyLoadBalancerClientConfig {

    private static final Logger log = LoggerFactory.getLogger(StrategyLoadBalancerClientConfig.class);

    @Bean
    ReactorLoadBalancer<ServiceInstance> reactorServiceInstanceLoadBalancer(
            Environment environment, LoadBalancerClientFactory clientFactory,
            LoadBalancerStrategyProperties properties, InFlightRequestTracker inFlightRequestTracker) {
        // set by LoadBalancerClientFactory in each child context: the service ID that context serves
        String serviceId = environment.getProperty(LoadBalancerClientFactory.PROPERTY_NAME);
        ObjectProvider<ServiceInstanceListSupplier> instances =
                clientFactory.getLazyProvider(serviceId, ServiceInstanceListSupplier.class);
        LoadBalancerStrategy strategy = properties.strategyFor(serviceId);
        log.info("Load balancing strategy for {}: {}", serviceId, strategy);
        return switch (strategy) {
            case ROUND_ROBIN -> new RoundRobinLoadBalancer(instances, serviceId);
            case RANDOM -> new RandomLoadBalancer(instances, serviceId);
            case LEAST_IN_FLIGHT -> new LeastInFlightLoadBalancer(instances, serviceId, inFlightRequestTracker);
            case WEIGHTED -> new WeightedLoadBalancer(instances, serviceId);
        };
    }
}
