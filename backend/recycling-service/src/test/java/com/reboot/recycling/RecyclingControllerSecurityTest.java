package com.reboot.recycling;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.flyway.enabled=false",
        "recycling.outbox-enabled=false",
        "recycling.recovery-enabled=false",
        "recycling.private-enabled=false",
        "management.endpoint.health.group.readiness.include=readinessState",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration"
})
@AutoConfigureMockMvc
@Import({RecyclingSecurity.class, RecyclingErrors.class, RequestIdFilter.class, OpenApiConfig.class})
class RecyclingControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtDecoder decoder;
    @MockBean RecyclingService service;
    @MockBean Directory directory;
    @MockBean RecyclingStore store;
    @MockBean OutboxPublisher outboxPublisher;
    @MockBean Recovery recovery;
    @MockBean org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @MockBean org.springframework.kafka.core.KafkaTemplate<String, String> kafkaTemplate;

    private final UUID id = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final RecyclingService.Actor provider = new RecyclingService.Actor(userId, organizationId);

    @BeforeEach
    void token() {
        when(decoder.decode("fixture")).thenReturn(Jwt.withTokenValue("fixture")
                .header("alg", "HS256").subject(userId.toString()).build());
        when(directory.actor(organizationId)).thenReturn(provider);
        when(directory.actor(null)).thenReturn(new RecyclingService.Actor(userId, null));
    }

    @Test
    void anonymousRequestIs401AndKeepsRequestId() throws Exception {
        mvc.perform(get("/api/v1/recycling").header("X-Request-Id", "recycling-401"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Request-Id", "recycling-401"))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void idempotencyKeyMustBeUuid() throws Exception {
        mvc.perform(post("/api/v1/recycling").header("Authorization", "Bearer fixture")
                .header("Idempotency-Key", "invalid-key").contentType("application/json")
                .content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void memberCannotWriteProviderAction() throws Exception {
        when(service.execute(any())).thenThrow(new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN));
        mvc.perform(post("/api/v1/recycling/" + id + "/accept")
                .header("Authorization", "Bearer fixture").header("Idempotency-Key", UUID.randomUUID())
                .param("organizationId", organizationId.toString()).contentType("application/json")
                .content("{\"expectedVersion\":1}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void missingCaseIs404AndVersionConflictIs409() throws Exception {
        when(service.read(any(), eq(id))).thenThrow(new RecyclingService.Failure(RecyclingService.Error.NOT_FOUND));
        mvc.perform(get("/api/v1/recycling/" + id).header("Authorization", "Bearer fixture"))
                .andExpect(status().isNotFound());

        when(service.execute(any())).thenThrow(new RecyclingService.Failure(RecyclingService.Error.VERSION_CONFLICT));
        mvc.perform(post("/api/v1/recycling/" + id + "/receive")
                .header("Authorization", "Bearer fixture").header("Idempotency-Key", UUID.randomUUID())
                .param("organizationId", organizationId.toString()).contentType("application/json")
                .content("{\"expectedVersion\":1}"))
                .andExpect(status().isConflict());
    }

    @Test
    void openApiRouteIsExposed() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }
}
