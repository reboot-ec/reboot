package com.reboot.recycling;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.UUID;

@Component
class Directory {
    private final RecyclingHttp http;
    private final URI identity;
    private final URI organization;
    private final boolean oidc;

    Directory(RecyclingHttp http,
              @Value("${recycling.identity-base-url:}") String identity,
              @Value("${recycling.organization-base-url:}") String organization,
              @Value("${recycling.oidc-enabled:false}") boolean oidc) {
        this.http = http;
        this.identity = http.origin(identity, "http://identity-service:8081");
        this.organization = http.origin(organization, "http://organization-service:8082");
        this.oidc = oidc;
    }

    static Jwt token() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof Jwt jwt)) {
            throw new RecyclingService.Failure(RecyclingService.Error.UNAUTHORIZED);
        }
        return jwt;
    }

    RecyclingService.Actor actor(UUID organizationId) {
        JsonNode data = fetch(identity, "/api/v1/identity/me", "identity");
        UUID id = RecyclingHttp.uuid(data, "id");
        if (!oidc && !id.toString().equalsIgnoreCase(token().getSubject())) throw RecyclingHttp.unavailable();
        return new RecyclingService.Actor(id, organizationId);
    }

    RecyclingService.Profile profile(UUID userId) {
        JsonNode data = fetch(identity, "/api/v1/identity/me", "identity");
        UUID actual = RecyclingHttp.uuid(data, "id");
        if (!oidc && !actual.toString().equalsIgnoreCase(token().getSubject())) throw RecyclingHttp.unavailable();
        if (!userId.equals(actual)) throw RecyclingHttp.unavailable();
        return new RecyclingService.Profile(RecyclingHttp.text(data, "status"),
                RecyclingHttp.text(data, "classificationStatus"), nullableText(data, "accountCategory"));
    }

    RecyclingService.Membership membership(RecyclingService.Actor actor) {
        UUID orgId = actor.organizationId();
        if (orgId == null || !activeRecyclingCenter(orgId)) {
            throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        }
        JsonNode data = fetch(organization, "/api/v1/organizations/" + orgId + "/members", "members");
        if (!data.isArray()) throw RecyclingHttp.unavailable();
        RecyclingService.Membership found = null;
        JsonNode org = null;
        for (JsonNode member : data) {
            if (!orgId.equals(RecyclingHttp.uuid(member, "organizationId"))) throw RecyclingHttp.unavailable();
            if (actor.userId().equals(RecyclingHttp.uuid(member, "userId"))
                    && "ACTIVE".equals(RecyclingHttp.text(member, "status"))) {
                if (found != null) throw RecyclingHttp.unavailable();
                if (org == null) org = fetch(organization, "/api/v1/organizations/" + orgId, "organization");
                found = new RecyclingService.Membership(RecyclingHttp.text(org, "organizationType"),
                        RecyclingHttp.text(org, "status"), "ACTIVE", RecyclingHttp.text(member, "role"));
            }
        }
        if (found == null) throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        return found;
    }

    boolean activeRecyclingCenter(UUID organizationId) {
        JsonNode data = fetch(organization, "/api/v1/organizations/" + organizationId, "organization");
        return organizationId.equals(RecyclingHttp.uuid(data, "id"))
                && "ACTIVE".equals(RecyclingHttp.text(data, "status"))
                && "RECYCLING_CENTER".equals(RecyclingHttp.text(data, "organizationType"));
    }

    private JsonNode fetch(URI origin, String path, String operation) {
        var reply = http.send(origin, path, "GET", token().getTokenValue(), null, true);
        if (reply.status() == 401) throw new RecyclingService.Failure(RecyclingService.Error.UNAUTHORIZED);
        if (reply.status() == 403 || reply.status() == 404) throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        if (reply.status() != 200) throw RecyclingHttp.unavailable();
        JsonNode data = reply.body().path("data");
        if (operation.equals("members")) return data;
        if (!data.isObject()) throw RecyclingHttp.unavailable();
        return data;
    }

    private String nullableText(JsonNode data, String field) {
        JsonNode value = data.path(field);
        if (value.isMissingNode() || value.isNull()) return null;
        if (!value.isTextual()) throw RecyclingHttp.unavailable();
        return value.asText();
    }
}
