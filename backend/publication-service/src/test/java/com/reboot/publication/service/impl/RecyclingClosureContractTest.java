package com.reboot.publication.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RecyclingClosureContractTest {
    @Test
    void closureProofSerializesTheDeviceContractFields() throws Exception {
        UUID coordination = UUID.randomUUID();
        UUID publication = UUID.randomUUID();
        UUID device = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        Instant consent = Instant.parse("2026-01-02T03:04:05Z");
        var proof = new RecyclingHoldService.Proof(new RecyclingHoldService.Binding(coordination, publication, device,
                operation, owner, 4, reservation, 7, consent), "CLOSED", consent);

        ObjectMapper mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var json = mapper.readTree(mapper.writeValueAsString(proof));
        assertThat(json.get("deviceId").asText()).isEqualTo(device.toString());
        assertThat(json.get("coordinationId").asText()).isEqualTo(coordination.toString());
        assertThat(json.get("operationId").asText()).isEqualTo(operation.toString());
        assertThat(json.get("ownerUserId").asText()).isEqualTo(owner.toString());
        assertThat(json.get("ownershipRevision").asLong()).isEqualTo(4);
        assertThat(json.get("reservationId").asText()).isEqualTo(reservation.toString());
        assertThat(json.get("state").asText()).isEqualTo("CLOSED");
        assertThat(json.get("consentAt").asText()).isEqualTo(consent.toString());
    }
}
