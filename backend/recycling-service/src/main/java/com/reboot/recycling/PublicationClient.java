package com.reboot.recycling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
class PublicationClient {
    record Closure(UUID publicationClosureId, Instant closedAt) {}
    record Eligibility(UUID publicationId, long listingVersion) {}

    private final RecyclingPrivateApi api;

    PublicationClient(RecyclingPrivateApi api) {
        this.api = api;
    }

    Eligibility eligibility(UUID publicationId) {
        JsonNode data = api.call("publication", "eligibility", "GET",
                publicationId + "/recycling-eligibility", null, false);
        if (data == null || !publicationId.equals(RecyclingHttp.uuid(data, "publicationId"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.INELIGIBLE);
        }
        long version = data.path("version").asLong(-1);
        if (version < 1 || !data.path("available").asBoolean(false)) {
            throw new RecyclingService.Failure(RecyclingService.Error.INELIGIBLE);
        }
        return new Eligibility(publicationId, version);
    }

    void hold(RecyclingRequest request) {
        JsonNode data = api.call("publication", "coord", "PUT", holdPath(request), binding(request), false);
        verify(data, request, "HELD");
    }

    boolean held(RecyclingRequest request) {
        JsonNode data = api.call("publication", "coord", "GET", holdPath(request) + "?" + query(request), null, false);
        if (data == null) return false;
        verify(data, request, "HELD");
        return true;
    }

    void release(RecyclingRequest request) {
        JsonNode data = api.call("publication", "coord", "DELETE", holdPath(request) + "?" + query(request), null, false);
        if (data != null) {
            verifyBinding(data, request);
            if (!"RELEASED".equals(RecyclingHttp.text(data, "state"))
                    && !"CANCELLED".equals(RecyclingHttp.text(data, "state"))) {
                throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
            }
        }
    }

    boolean released(RecyclingRequest request) {
        JsonNode data = api.call("publication", "coord", "GET", holdPath(request) + "?" + query(request), null, false);
        if (data == null) return false;
        verifyBinding(data, request);
        String state = RecyclingHttp.text(data, "state");
        return "RELEASED".equals(state) || "CANCELLED".equals(state);
    }

    Optional<Closure> close(RecyclingRequest request) {
        String path = holdPath(request) + "/closure?" + query(request);
        JsonNode data = api.call("publication", "close", "PUT", path, null, false);
        if (data == null) return Optional.empty();
        verify(data, request, "CLOSED");
        UUID closure = RecyclingHttp.uuid(data, "publicationClosureId");
        if (!request.coordinationId().equals(closure)) throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        return Optional.of(new Closure(closure, instant(data, "closedAt")));
    }

    Optional<Closure> closure(RecyclingRequest request) {
        JsonNode data = api.call("publication", "close", "GET",
                holdPath(request) + "/closure?" + query(request), null, false);
        if (data == null) return Optional.empty();
        verify(data, request, "CLOSED");
        UUID closure = RecyclingHttp.uuid(data, "publicationClosureId");
        if (!request.coordinationId().equals(closure)) throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        return Optional.of(new Closure(closure, instant(data, "closedAt")));
    }

    private String holdPath(RecyclingRequest request) {
        return request.publicationId() + "/recycling-holds/" + request.coordinationId();
    }

    private JsonNode binding(RecyclingRequest request) {
        ObjectNode body = api.object();
        body.put("deviceId", request.deviceId().toString()).put("operationId", request.id().toString())
                .put("requesterId", request.ownerId().toString())
                .put("providerOrganizationId", request.providerOrganizationId().toString())
                .put("ownershipRevision", request.ownershipRevision()).put("consentId", request.consentId().toString())
                .put("reservationId", request.reservationId().toString()).put("coordinationId", request.coordinationId().toString());
        return body;
    }

    private String query(RecyclingRequest request) {
        return "deviceId=" + request.deviceId() + "&operationId=" + request.id() + "&ownerUserId=" + request.ownerId()
                + "&ownershipRevision=" + request.ownershipRevision() + "&reservationId=" + request.reservationId()
                + "&listingVersion=" + request.listingVersion() + "&consentAt=" + request.consentAt();
    }

    private void verify(JsonNode data, RecyclingRequest request, String expectedState) {
        verifyBinding(data, request);
        if (!expectedState.equals(RecyclingHttp.text(data, "state"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
        JsonNode affected = data.path("affectedPublicationIds");
        if (!affected.isArray()) throw RecyclingHttp.unavailable();
        for (JsonNode id : affected) {
            if (!id.isTextual()) throw RecyclingHttp.unavailable();
            try {
                UUID.fromString(id.asText());
            } catch (IllegalArgumentException malformed) {
                throw RecyclingHttp.unavailable();
            }
        }
    }

    private void verifyBinding(JsonNode data, RecyclingRequest request) {
        if (data == null || !request.deviceId().equals(RecyclingHttp.uuid(data, "deviceId"))
                || !request.id().equals(RecyclingHttp.uuid(data, "operationId"))
                || !request.ownerId().equals(RecyclingHttp.uuid(data, "requesterId"))
                || !request.providerOrganizationId().equals(RecyclingHttp.uuid(data, "providerOrganizationId"))
                || request.ownershipRevision() != data.path("ownershipRevision").asLong(-1)
                || !request.consentId().equals(RecyclingHttp.uuid(data, "consentId"))
                || !request.reservationId().equals(RecyclingHttp.uuid(data, "reservationId"))
                || !request.coordinationId().equals(RecyclingHttp.uuid(data, "coordinationId"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
    }

    private Instant instant(JsonNode data, String field) {
        try {
            return Instant.parse(RecyclingHttp.text(data, field));
        } catch (java.time.DateTimeException invalid) {
            throw RecyclingHttp.unavailable();
        }
    }
}
