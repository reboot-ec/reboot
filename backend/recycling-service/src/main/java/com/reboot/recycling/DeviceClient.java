package com.reboot.recycling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class DeviceClient {
    record Eligibility(UUID deviceId, UUID ownerId, UUID ownerOrganizationId, long ownershipRevision,
                       String status, boolean reserved) {}

    private final RecyclingPrivateApi api;

    DeviceClient(RecyclingPrivateApi api) {
        this.api = api;
    }

    boolean eligible(UUID deviceId, UUID ownerId) {
        Eligibility result = eligibility(deviceId, ownerId);
        return result != null && result.ownerOrganizationId() == null && "ACTIVE".equals(result.status())
                && !result.reserved();
    }

    Eligibility eligibility(UUID deviceId, UUID ownerId) {
        JsonNode data = api.call("device", "eligibility", "GET", deviceId + "/eligibility/recycling", null, false);
        if (data == null) return null;
        UUID actualDevice = RecyclingHttp.uuid(data, "deviceId");
        UUID actualOwner = RecyclingHttp.uuid(data, "ownerUserId");
        if (!deviceId.equals(actualDevice) || !ownerId.equals(actualOwner)) {
            throw new RecyclingService.Failure(RecyclingService.Error.INELIGIBLE);
        }
        long revision = RecyclingHttp.number(data, "ownershipRevision");
        if (revision < 0 || !data.path("reserved").isBoolean()) throw RecyclingHttp.unavailable();
        UUID ownerOrganization = data.path("ownerOrganizationId").isNull() ? null
                : RecyclingHttp.uuid(data, "ownerOrganizationId");
        return new Eligibility(actualDevice, actualOwner, ownerOrganization, revision,
                RecyclingHttp.text(data, "status"), data.path("reserved").booleanValue());
    }

    void registerConsent(RecyclingRequest request, RecyclingService.Actor owner) {
        if (!request.ownerId().equals(owner.userId()) || owner.organizationId() != null) {
            throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        }
        JsonNode data = api.call("device", "consent", "PUT", request.deviceId() + "/recycling-consents/"
                + request.consentId(), binding(request), true);
        verifyBinding(data, request);
        if (!"GRANTED".equals(RecyclingHttp.text(data, "state"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
    }

    void revokeConsent(RecyclingRequest request) {
        JsonNode data = api.call("device", "consent", "DELETE", request.deviceId() + "/recycling-consents/"
                + request.consentId() + "?" + query(request), null, false);
        if (data != null) {
            verifyBinding(data, request);
            if (!"REVOKED".equals(RecyclingHttp.text(data, "state"))) {
                throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
            }
        }
    }

    void reserve(RecyclingRequest request) {
        JsonNode data = reservation(request, "PUT");
        verifyBinding(data, request);
        if (!"RECYCLING".equals(RecyclingHttp.text(data, "purpose"))
                || !"reboot-recycling-service".equals(RecyclingHttp.text(data, "serviceSubject"))
                || !"ACTIVE".equals(RecyclingHttp.text(data, "state"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
    }

    boolean active(RecyclingRequest request) {
        JsonNode data = reservation(request, "GET");
        if (data == null) return false;
        verifyBinding(data, request);
        String state = RecyclingHttp.text(data, "state");
        if (!"RECYCLING".equals(RecyclingHttp.text(data, "purpose"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
        if (!"ACTIVE".equals(state)) return false;
        if (!"reboot-recycling-service".equals(RecyclingHttp.text(data, "serviceSubject"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
        return true;
    }

    void release(RecyclingRequest request) {
        JsonNode data = reservation(request, "DELETE");
        if (data != null) verifyBinding(data, request);
    }

    boolean released(RecyclingRequest request) {
        JsonNode data = reservation(request, "GET");
        if (data == null) return false;
        verifyBinding(data, request);
        if (!"RECYCLING".equals(RecyclingHttp.text(data, "purpose"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
        String state = RecyclingHttp.text(data, "state");
        return "RELEASED".equals(state) || "CANCELLED".equals(state);
    }

    boolean completed(RecyclingRequest request) {
        String path = request.deviceId() + "/reservations/" + request.reservationId()
                + "/recycling-completions/" + request.completionId() + "?purpose=RECYCLING&operationId="
                + request.id() + "&requesterId=" + request.ownerId() + "&providerOrganizationId="
                + request.providerOrganizationId() + "&ownershipRevision=" + request.ownershipRevision()
                + "&consentId=" + request.consentId();
        JsonNode data = api.call("device", "complete", "GET", path, null, false);
        if (data == null) return false;
        verifyCompletion(data, request, request.coordinationId());
        return true;
    }

    boolean complete(RecyclingRequest request, UUID publicationClosureId, RecyclingService.Actor provider) {
        if (!request.providerOrganizationId().equals(provider.organizationId())) {
            throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        }
        String path = request.deviceId() + "/reservations/" + request.reservationId()
                + "/recycling-completions/" + request.completionId() + "?purpose=RECYCLING&operationId="
                + request.id() + "&requesterId=" + request.ownerId() + "&providerOrganizationId="
                + request.providerOrganizationId() + "&ownershipRevision=" + request.ownershipRevision()
                + "&consentId=" + request.consentId() + "&publicationClosureId=" + publicationClosureId;
        JsonNode data = api.call("device", "complete", "PUT", path, null, true);
        verifyCompletion(data, request, publicationClosureId);
        return true;
    }

    private void verifyCompletion(JsonNode data, RecyclingRequest request, UUID publicationClosureId) {
        verifyBinding(data, request);
        if (!publicationClosureId.toString().equals(RecyclingHttp.text(data, "publicationClosureId"))
                || !request.completionId().equals(RecyclingHttp.uuid(data, "completionId"))
                || !"COMMITTED".equals(RecyclingHttp.text(data, "outcome"))
                || !"RECYCLED".equals(RecyclingHttp.text(data, "status"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
    }

    private JsonNode reservation(RecyclingRequest request, String method) {
        String path = request.deviceId() + "/reservations/" + request.reservationId() + "?purpose=RECYCLING&operationId="
                + request.id() + "&requesterId=" + request.ownerId() + "&providerOrganizationId="
                + request.providerOrganizationId() + "&ownershipRevision=" + request.ownershipRevision()
                + "&consentId=" + request.consentId();
        return api.call("device", "reserve", method, path, method.equals("PUT") ? binding(request) : null, false);
    }

    private JsonNode binding(RecyclingRequest request) {
        ObjectNode body = api.object();
        body.put("deviceId", request.deviceId().toString()).put("operationId", request.id().toString())
                .put("requesterId", request.ownerId().toString())
                .put("providerOrganizationId", request.providerOrganizationId().toString())
                .put("ownershipRevision", request.ownershipRevision()).put("consentId", request.consentId().toString())
                .put("reservationId", request.reservationId().toString());
        return body;
    }

    private String query(RecyclingRequest request) {
        return "deviceId=" + request.deviceId() + "&operationId=" + request.id() + "&requesterId=" + request.ownerId()
                + "&providerOrganizationId=" + request.providerOrganizationId() + "&ownershipRevision="
                + request.ownershipRevision() + "&consentId=" + request.consentId()
                + "&reservationId=" + request.reservationId();
    }

    private void verifyBinding(JsonNode data, RecyclingRequest request) {
        if (data == null || !request.deviceId().equals(RecyclingHttp.uuid(data, "deviceId"))
                || !request.id().equals(RecyclingHttp.uuid(data, "operationId"))
                || !request.ownerId().equals(RecyclingHttp.uuid(data, "requesterId"))
                || !request.providerOrganizationId().equals(RecyclingHttp.uuid(data, "providerOrganizationId"))
                || request.ownershipRevision() != data.path("ownershipRevision").asLong(-1)
                || !request.consentId().equals(RecyclingHttp.uuid(data, "consentId"))
                || !request.reservationId().equals(RecyclingHttp.uuid(data, "reservationId"))) {
            throw new RecyclingService.Failure(RecyclingService.Error.EVIDENCE_MISMATCH);
        }
    }
}
