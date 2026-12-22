package com.learning.discovery.gateway.loadbalancer;

/** Instance-selection algorithms the gateway can use for a service; picked per service in application.yml. */
enum LoadBalancerStrategy {
    /** Spring Cloud's default: instances in turn. */
    ROUND_ROBIN,
    /** Spring Cloud's RandomLoadBalancer: any instance, uniformly at random. */
    RANDOM,
    /** Custom: the instance with the fewest requests currently in flight through this gateway. */
    LEAST_IN_FLIGHT,
    /** Custom: smooth weighted round robin, weight read from the instance's Eureka metadata. */
    WEIGHTED
}
