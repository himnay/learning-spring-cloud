package com.learning.discovery.order.client;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.client.discovery.simple.SimpleDiscoveryClientAutoConfiguration;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.cloud.commons.util.UtilAutoConfiguration;
import org.springframework.cloud.loadbalancer.config.BlockingLoadBalancerClientAutoConfiguration;
import org.springframework.cloud.loadbalancer.config.LoadBalancerAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs {@link UserClient} through the real Spring Cloud LoadBalancer, with a discovery client that knows no
 * user-service instance. No Eureka, no database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.security.user.name=admin", "spring.security.user.password=admin"})
class UserClientTest {

    @Autowired
    private UserClient userClient;

    @Test
    void noRegisteredInstanceMeansNoUser() {
        assertThat(userClient.fetchUser(1L)).isEmpty();
    }

    @Configuration
    @Import(UserClient.class)
    @ImportAutoConfiguration({UtilAutoConfiguration.class, SimpleDiscoveryClientAutoConfiguration.class,
            LoadBalancerAutoConfiguration.class, BlockingLoadBalancerClientAutoConfiguration.class,
            org.springframework.cloud.client.loadbalancer.LoadBalancerAutoConfiguration.class})
    static class TestConfig {

        @Bean
        @LoadBalanced
        RestClient.Builder loadBalancedRestClientBuilder() {
            return RestClient.builder();
        }
    }
}
