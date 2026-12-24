package com.reboot.donation;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.UUID;

import static com.reboot.donation.Dependencies.*;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Error.*;

@Component
class Directory implements Access {
    private final Dependencies calls;
    private final URI identity;
    private final URI organization;
    private final boolean oidc;

    Directory(Dependencies calls, @Value("${donation.identity-base-url:}") String identity,
              @Value("${donation.organization-base-url:}") String organization,
              @Value("${donation.oidc-enabled:false}") boolean oidc) {
        this.calls = calls;
        this.identity = calls.origin(identity, "http://identity-service:8081");
        this.organization = calls.origin(organization, "http://organization-service:8082");
        this.oidc = oidc;
    }

    static Jwt token() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof Jwt jwt))
            throw new Failure(UNAUTHORIZED);
        return jwt;
    }

    private JsonNode fetch(URI origin, String path, String operation) {
        if (origin == null) throw unavailable();
        var reply = calls.get(() -> calls.send(operation.equals("profile") ? "identity" : "organization",
                operation, HttpRequest.newBuilder(origin.resolve(path)).GET()
                        .header("Authorization", "Bearer " + token().getTokenValue())));
        if (reply.status() == 401) throw new Failure(UNAUTHORIZED);
        if (reply.status() == 403 || reply.status() == 404) throw new Failure(FORBIDDEN);
        if (reply.status() != 200) throw unavailable();
        return reply.body().path("data");
    }

    private JsonNode identity() {
        var data = fetch(identity, "/api/v1/identity/me", "profile");
        if (!oidc && !id(data,"id").toString().equalsIgnoreCase(token().getSubject())) throw unavailable();
        return data;
    }

    Actor actor(UUID organizationId) {
        return new Actor(id(identity(),"id"),organizationId);
    }

    public Profile profile(UUID expected) {
        var data = identity();
        if (!expected.equals(id(data,"id"))) throw unavailable();
        return new Profile(field(data,"status"),field(data,"classificationStatus"),field(data,"accountCategory"),false);
    }

    public boolean activeInstitution(UUID org) {
        var data = fetch(organization,"/api/v1/organizations/"+org,"institution");
        if (!org.equals(id(data,"id"))) throw unavailable();
        return "ACTIVE".equals(field(data,"status")) && "INSTITUTION".equals(field(data,"organizationType"));
    }

    public Membership membership(Actor actor) {
        UUID org = actor.organizationId();
        if (!activeInstitution(org)) throw new Failure(FORBIDDEN);
        var members = fetch(organization,"/api/v1/organizations/"+org+"/members","members");
        if (!members.isArray()) throw unavailable();
        Membership found = null;
        for (var member : members) {
            if (!org.equals(id(member,"organizationId"))) throw unavailable();
            if (actor.userId().equals(id(member,"userId")) && "ACTIVE".equals(field(member,"status"))) {
                if (found != null) throw unavailable();
                found = new Membership("INSTITUTION","ACTIVE","ACTIVE",field(member,"role"));
            }
        }
        if (found == null) throw new Failure(FORBIDDEN);
        return found;
    }
}
