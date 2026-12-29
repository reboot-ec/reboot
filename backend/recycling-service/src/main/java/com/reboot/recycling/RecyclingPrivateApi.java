package com.reboot.recycling;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

@Component
class RecyclingPrivateApi {
    private final RecyclingHttp http;
    private final ObjectMapper json;
    private final URI device;
    private final URI publication;
    private final String directory;
    private final String subject;
    private final String issuer;
    private final JwtDecoder verifier;

    RecyclingPrivateApi(RecyclingHttp http, ObjectMapper json, Environment environment) {
        this.http = http;
        this.json = json;
        device = http.origin(environment.getProperty("recycling.device-base-url", ""), "http://device-service:8083");
        publication = http.origin(environment.getProperty("recycling.publication-base-url", ""),
                "http://publication-service:8084");
        directory = environment.getProperty("recycling.token-directory", "");
        subject = environment.getProperty("recycling.workload-subject", "reboot-recycling-service");
        if (!environment.getProperty("recycling.private-enabled", Boolean.class, false)) {
            issuer = "";
            verifier = null;
            return;
        }
        issuer = environment.getRequiredProperty("recycling.workload-issuer");
        String jwks = environment.getRequiredProperty("recycling.workload-jwks-uri");
        for (String value : List.of(issuer, jwks)) {
            URI uri = URI.create(value);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) {
                throw new IllegalArgumentException("Private workload issuer and JWKS must use trusted HTTPS origins");
            }
        }
        if (directory.isBlank() || !"reboot-recycling-service".equals(subject)) {
            throw new IllegalArgumentException("Incomplete or mismatched Recycling workload identity");
        }
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(new org.springframework.boot.web.client.RestTemplateBuilder()
                        .setConnectTimeout(java.time.Duration.ofSeconds(1))
                        .setReadTimeout(java.time.Duration.ofSeconds(2)).build()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        verifier = decoder;
    }

    JsonNode call(String provider, String operation, String method, String path, JsonNode body,
                  boolean forwardUser) {
        URI origin = "device".equals(provider) ? device : publication;
        String raw = credential(provider, operation);
        String requester = forwardUser ? Directory.token().getTokenValue() : null;
        var reply = http.send(origin, "/api/v1/internal/" + provider + "s/" + path, method, raw, requester, body,
                method.equals("GET") || method.equals("PUT") || method.equals("DELETE"));
        if (reply.status() == 404 && method.equals("GET")) return null;
        if (reply.status() == 404) throw new RecyclingService.Failure(RecyclingService.Error.NOT_FOUND);
        if (reply.status() == 401) throw new RecyclingService.Failure(RecyclingService.Error.UNAUTHORIZED);
        if (reply.status() == 403) throw new RecyclingService.Failure(RecyclingService.Error.FORBIDDEN);
        if (reply.status() == 409 || reply.status() == 422) {
            String code = reply.body().at("/error/code").asText("");
            throw new RecyclingService.Failure(code.contains("MISMATCH")
                    ? RecyclingService.Error.EVIDENCE_MISMATCH : RecyclingService.Error.INELIGIBLE);
        }
        if (reply.status() != 200 && !(method.equals("PUT") && reply.status() == 201)) {
            throw RecyclingHttp.unavailable();
        }
        JsonNode data = reply.body().path("data");
        if (!data.isObject()) throw RecyclingHttp.unavailable();
        return data;
    }

    private String credential(String provider, String operation) {
        if (verifier == null) throw RecyclingHttp.unavailable();
        try {
            String raw = Files.readString(Path.of(directory, provider + "-" + operation + ".jwt")).strip();
            var token = verifier.decode(raw);
            Instant now = Instant.now();
            String target = "reboot-" + provider;
            if (!subject.equals(token.getSubject())
                    || !"reboot-recycling-service".equals(token.getClaims().get("azp"))
                    || token.getAudience() == null || !token.getAudience().contains(target)
                    || token.getIssuedAt() == null || token.getIssuedAt().isAfter(now)
                    || token.getExpiresAt() == null || !token.getExpiresAt().isAfter(now)
                    || token.getExpiresAt().isAfter(token.getIssuedAt().plusSeconds(300))
                    || (token.getNotBefore() != null && token.getNotBefore().isAfter(now))
                    || !(token.getClaims().get("scope") instanceof String scopes)
                    || !Arrays.asList(scopes.split(" ")).contains(provider + ":" + operation + ":recycling")) {
                throw RecyclingHttp.unavailable();
            }
            return raw;
        } catch (java.io.IOException | org.springframework.security.oauth2.jwt.JwtException
                 | IllegalArgumentException failure) {
            throw RecyclingHttp.unavailable();
        }
    }

    ObjectNode object() {
        return json.createObjectNode();
    }
}
