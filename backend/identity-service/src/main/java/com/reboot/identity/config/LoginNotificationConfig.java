package com.reboot.identity.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.HttpClientErrorException;

import java.time.Duration;

@Configuration
public class LoginNotificationConfig {

    @Bean
    ThreadPoolTaskExecutor loginNotificationExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix("login-notification-");
        return executor;
    }

    @Bean
    CircuitBreaker loginWebhookCircuitBreaker() {
        return CircuitBreaker.of("login-webhook", CircuitBreakerConfig.custom()
                .slidingWindowSize(5)
                .minimumNumberOfCalls(5)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(15))
                .permittedNumberOfCallsInHalfOpenState(1)
                .ignoreException(failure -> failure instanceof HttpClientErrorException clientError
                        && clientError.getStatusCode().value() != 429)
                .build());
    }
}
