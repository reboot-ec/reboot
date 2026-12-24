package com.reboot.donation;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.env.Environment;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.reboot.donation.Dependencies.*;
import static com.reboot.donation.DonationService.*;
import static com.reboot.donation.DonationService.Error.*;

@Component
class PrivateApi {
    private final Dependencies calls;
    private final JwtDecoder verifier;
    private final URI device;
    private final URI publication;
    private final String subject;
    private final String directory;

    PrivateApi(Dependencies calls, Environment env, org.springframework.boot.web.client.RestTemplateBuilder http) {
        this.calls = calls;
        device = calls.origin(env.getProperty("donation.device-base-url",""),"http://device-service:8083");
        publication = calls.origin(env.getProperty("donation.publication-base-url",""),"http://publication-service:8084");
        subject = env.getProperty("donation.workload-subject","");
        directory = env.getProperty("donation.token-directory","");
        if (!env.getProperty("donation.private-enabled",Boolean.class,false)) {
            verifier = null;
            return;
        }
        String issuer = env.getRequiredProperty("donation.workload-issuer");
        String jwks = env.getRequiredProperty("donation.workload-jwks-uri");
        for (String address : List.of(issuer,jwks)) {
            URI uri = URI.create(address);
            if (!"https".equals(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null)
                throw new IllegalArgumentException("Trusted HTTPS issuer and JWKS required");
        }
        if (subject.isBlank() || directory.isBlank() || device==null || publication==null)
            throw new IllegalArgumentException("Incomplete private provider configuration");
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(http.setConnectTimeout(java.time.Duration.ofSeconds(1))
                        .setReadTimeout(java.time.Duration.ofSeconds(2)).build()).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        verifier = decoder;
    }

    String subject() { return subject; }

    private String credential(String provider, String operation) {
        if (verifier == null) throw unavailable();
        try {
            String raw = Files.readString(Path.of(directory,provider+"-"+operation+".jwt")).strip();
            if (raw.isBlank()) throw unavailable();
            var jwt = verifier.decode(raw);
            var now = Instant.now();
            if (!subject.equals(jwt.getSubject()) || !"reboot-donation-service".equals(jwt.getClaims().get("azp"))
                    || jwt.getAudience()==null || !jwt.getAudience().contains("reboot-"+provider)
                    || jwt.getIssuedAt()==null || jwt.getIssuedAt().isAfter(now)
                    || jwt.getExpiresAt()==null || !jwt.getExpiresAt().isAfter(now)
                    || jwt.getExpiresAt().isAfter(jwt.getIssuedAt().plusSeconds(300))
                    || (jwt.getNotBefore()!=null && jwt.getNotBefore().isAfter(now))
                    || !(jwt.getClaims().get("scope") instanceof String scopes)
                    || !Arrays.asList(scopes.split(" ")).contains(provider+":"+operation+":donation")) throw unavailable();
            return raw;
        } catch (java.io.IOException | org.springframework.security.oauth2.jwt.JwtException | IllegalArgumentException e) {
            throw unavailable();
        }
    }

    JsonNode call(String provider, String op, String method, String path, boolean user) {
        URI origin = provider.equals("device") ? device : publication;
        if (origin == null) throw unavailable();
        var request = HttpRequest.newBuilder(origin.resolve("/api/v1/internal/"+provider+"s/"+path))
                .method(method,HttpRequest.BodyPublishers.noBody())
                .header("Authorization","Bearer "+credential(provider,op));
        if (user) request.header("X-Requester-Authorization","Bearer "+Directory.token().getTokenValue());
        String action = op+"_"+method;
        var reply = method.equals("GET") ? calls.get(() -> calls.send(provider,action,request))
                : calls.send(provider,action,request);
        if (reply.status()==404 && method.equals("GET")) return null;
        if (reply.status()==401 || reply.status()==403) throw new Failure(FORBIDDEN);
        if (reply.status()==409 || reply.status()==422) {
            String code = reply.body().at("/error/code").asText();
            if (code.contains("MISMATCH")) throw new Failure(EVIDENCE_MISMATCH);
            if ("DEVICE_RESERVED".equals(code)) throw new Failure(DEVICE_RESERVED);
            throw new Failure(INELIGIBLE);
        }
        if (reply.status()!=200 && !(method.equals("PUT") && reply.status()==201)) throw unavailable();
        var data = reply.body().path("data");
        if (!data.isObject()) throw unavailable();
        return data;
    }

    static long number(JsonNode data, String key) {
        var value = data.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw unavailable();
        return value.longValue();
    }

    static boolean flag(JsonNode data, String key) {
        if (!data.path(key).isBoolean()) throw unavailable();
        return data.get(key).booleanValue();
    }

    static Instant time(JsonNode data, String key) {
        try { return Instant.parse(field(data,key)); }
        catch (java.time.DateTimeException invalid) { throw unavailable(); }
    }

    static void match(JsonNode data, String field, UUID expected) {
        if (!expected.equals(id(data,field))) throw new Failure(EVIDENCE_MISMATCH);
    }
}
