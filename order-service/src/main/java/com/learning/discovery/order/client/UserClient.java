package com.learning.discovery.order.client;

import com.learning.discovery.order.model.UserSummary;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Optional;

// Calls user-service directly (bypassing gateway-service) to show service-to-service
// load-balanced calls: "https://USER-SERVICE" is a Eureka service id, resolved to a live
// instance by Spring Cloud LoadBalancer because the RestClient.Builder is @LoadBalanced.
// user-service is secured with the same shared credentials, so every call sends Basic auth; TLS (with
// order-service's client certificate) comes from LoadBalancerConfig.
@Slf4j
@Component
public class UserClient {

    private final RestClient restClient;

    public UserClient(@LoadBalanced RestClient.Builder loadBalancedRestClientBuilder,
                      @Value("${spring.security.user.name}") String username,
                      @Value("${spring.security.user.password}") String password) {
        this.restClient = loadBalancedRestClientBuilder
                .baseUrl("https://USER-SERVICE")
                .defaultHeaders(headers -> headers.setBasicAuth(username, password))
                .build();
    }

    /**
     * Empty when user-service cannot answer: an error status, a failed or timed-out call, or no registered instance.
     * The caller then returns the order without its user, so a reader of the response cannot see what went wrong; the log line here says it.
     */
    public Optional<UserSummary> fetchUser(Long userId) {
        try {
            return Optional.ofNullable(restClient.get()
                    .uri("/api/users/{id}", userId)
                    .retrieve()
                    .body(UserSummary.class));
        } catch (RestClientException | IllegalStateException ex) {
            // IllegalStateException is how Spring Cloud LoadBalancer reports "No instances available for USER-SERVICE"
            log.warn("Could not fetch user {} from user-service: {}", userId, ex.getMessage());
            return Optional.empty();
        }
    }
}
