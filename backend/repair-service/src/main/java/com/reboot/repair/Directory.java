package com.reboot.repair;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.UUID;

import static com.reboot.repair.Dependencies.*;
import static com.reboot.repair.RepairAccess.*;

@Component
class Directory {
    private final Dependencies calls;
    private final URI identity;
    private final URI organization;
    private final boolean oidc;

    Directory(Dependencies calls, @Value("${repair.identity-base-url:}") String identity,
              @Value("${repair.organization-base-url:}") String organization,
              @Value("${repair.oidc-enabled:false}") boolean oidc) {
        this.calls = calls;
        this.identity = calls.origin(identity, "http://identity-service:8081");
        this.organization = calls.origin(organization, "http://organization-service:8082");
        this.oidc = oidc;
    }

    private JsonNode fetch(URI origin, String path, String operation, Jwt token) {
        if (origin == null) throw unavailable();
        var reply = calls.get(() -> calls.send(operation.equals("profile") ? "identity" : "organization",
                operation, HttpRequest.newBuilder(origin.resolve(path)).GET()
                        .header("Authorization", "Bearer " + token.getTokenValue())));
        if (reply.status() == 401) throw new RepairException("UNAUTHORIZED");
        if (reply.status() == 403) throw new RepairException("FORBIDDEN");
        if (reply.status() == 404 && operation.equals("shop")) throw new RepairException("INELIGIBLE_SHOP");
        if (reply.status() != 200) throw unavailable();
        return reply.body().path("data");
    }

    Actor profile(Jwt token) {
        var data = fetch(identity, "/api/v1/identity/me", "profile", token);
        UUID user = id(data, "id");
        if (!oidc && !user.toString().equalsIgnoreCase(token.getSubject())) throw unavailable();
        String classification = field(data, "classificationStatus");
        if (!"ACTIVE".equals(field(data,"status")) || "PENDING".equals(classification)
                || "CONFLICT".equals(classification)) throw new RepairException("FORBIDDEN");
        String category = field(data, "accountCategory");
        if (!"VERIFIED".equals(classification)
                || !("INDIVIDUAL".equals(category) || "ORGANIZATIONAL".equals(category))) throw unavailable();
        return new Actor(user, category, classification, null);
    }

    void shop(Jwt token, UUID shop) {
        var data = fetch(organization, "/api/v1/organizations/" + shop, "shop", token);
        if (!shop.equals(id(data, "id"))) throw unavailable();
        if (!"ACTIVE".equals(field(data, "status")) || !"REPAIR_SHOP".equals(field(data, "organizationType"))) {
            throw new RepairException("INELIGIBLE_SHOP");
        }
    }

    Actor scoped(Jwt token, Actor actor, UUID shop) {
        if (shop == null) {
            if (!"INDIVIDUAL".equals(actor.accountCategory())) throw new RepairException("FORBIDDEN");
            return actor;
        }
        if (!"ORGANIZATIONAL".equals(actor.accountCategory())) throw new RepairException("FORBIDDEN");
        shop(token, shop);
        var members = fetch(organization, "/api/v1/organizations/" + shop + "/members", "members", token);
        if (!members.isArray()) throw unavailable();
        Membership match = null;
        for (var member : members) {
            if (!shop.equals(id(member, "organizationId"))) throw unavailable();
            if (actor.userId().equals(id(member, "userId")) && "ACTIVE".equals(field(member, "status"))) {
                if (match != null) throw unavailable();
                match = new Membership(shop, field(member, "role"));
            }
        }
        if (match == null) throw new RepairException("FORBIDDEN");
        return new Actor(actor.userId(), actor.accountCategory(), actor.classificationStatus(), match);
    }
}
