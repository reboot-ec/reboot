package com.reboot.organization.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "organization.oidc.enabled", havingValue = "true")
public class IdentityClientResilienceConfig {
    private static final Logger log = LoggerFactory.getLogger(IdentityClientResilienceConfig.class);

    @Bean
    CircuitBreaker identityProfileCircuitBreaker() {
        var circuit = CircuitBreaker.of("identity-profile", CircuitBreakerConfig.custom()
                .slidingWindowSize(10)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(20))
                .permittedNumberOfCallsInHalfOpenState(2)
                .ignoreExceptions(HttpClientErrorException.class)
                .build());
        circuit.getEventPublisher().onStateTransition(event ->
                log.info("Identity profile circuit: {}", event.getStateTransition()));
        return circuit;
    }

    @Bean
    Retry identityProfileRetry() {
        return Retry.of("identity-profile", RetryConfig.custom()
                .maxAttempts(3)
                .intervalFunction(IntervalFunction.ofExponentialBackoff(100L, 2))
                .retryOnException(error -> error instanceof ResourceAccessException
                        || error instanceof HttpServerErrorException.InternalServerError
                        || error instanceof HttpServerErrorException.BadGateway
                        || error instanceof HttpServerErrorException.ServiceUnavailable
                        || error instanceof HttpServerErrorException.GatewayTimeout)
                .build());
    }
}
