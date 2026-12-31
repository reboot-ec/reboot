package com.reboot.device.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.reboot.common.web.BearerClient;
import com.reboot.device.exception.DeviceApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@Component
public class PublicationClosureClient {
    private final BearerClient publication;
    private final String tokenFile;

    public PublicationClosureClient(@Value("${device.publication-url:}") String url,
                                    @Value("${device.allow-local-docker-http:false}") boolean localHttp,
                                    @Value("${device.publication-closure-token-file:}") String tokenFile,
                                    @Value("${device.publication-connect-timeout-ms:1000}") int connect,
                                    @Value("${device.publication-read-timeout-ms:2000}") int read) {
        publication = new BearerClient(url, localHttp, "http://publication-service:8084", connect, read);
        this.tokenFile = tokenFile;
    }

    public Closure get(UUID deviceId, UUID coordinationId, UUID operationId, UUID ownerUserId,
                       long ownershipRevision, UUID reservationId) {
        final String token;
        try {
            token = Files.readString(Path.of(tokenFile)).strip();
        } catch (Exception e) {
            throw new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                    "Publication closure could not be verified.");
        }
        if (token.isBlank() || token.contains("\n") || token.contains("\r")) {
            throw new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                    "Publication closure could not be verified.");
        }
        String path = "/api/v1/internal/publications/devices/" + deviceId
                + "/recycling-holds/" + coordinationId + "/closure"
                + "?operationId=" + operationId + "&ownerUserId=" + ownerUserId
                + "&ownershipRevision=" + ownershipRevision + "&reservationId=" + reservationId;
        return publication.get(path, token, Closure.class, status -> status == 404
                ? new DeviceApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Recycling closure not found.")
                : new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                "Publication closure could not be verified."), () ->
                new DeviceApiException(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                        "Publication closure could not be verified."));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Closure(UUID deviceId, UUID coordinationId, UUID operationId, UUID ownerUserId,
                          Long ownershipRevision, UUID reservationId, String state, String consentAt) {}
}
