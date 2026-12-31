package com.reboot.device.controller;

import com.reboot.device.config.DeviceSecurityErrorHandler;
import com.reboot.device.config.RequestIdFilter;
import com.reboot.device.config.SecurityConfig;
import com.reboot.device.service.DeviceService;
import com.reboot.device.service.DeviceAccessClient;
import com.reboot.device.exception.DeviceApiException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(value = DeviceController.class, properties =
        "device.jwt.secret=" + DeviceControllerSecurityTest.SECRET)
@Import({SecurityConfig.class, DeviceSecurityErrorHandler.class, RequestIdFilter.class})
class DeviceControllerSecurityTest {

    static final String SECRET = "device-test-key-32-bytes-minimum-only";
    private final UUID actor = UUID.randomUUID();

    @MockBean
    private DeviceAccessClient access;

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private DeviceService deviceService;

    @Test
    void allowsPreflightWithoutBearer() throws Exception {
        mockMvc.perform(options("/api/v1/devices/" + UUID.randomUUID())
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "PATCH")
                        .header("Access-Control-Request-Headers", "Authorization, Content-Type, X-Request-Id"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
                .andExpect(header().string("Access-Control-Allow-Methods", "GET,POST,PATCH,OPTIONS"))
                .andExpect(header().string("Access-Control-Allow-Headers", "Authorization, Content-Type, X-Request-Id"));
    }

    @Test
    void rejectsUnlistedOrigin() throws Exception {
        mockMvc.perform(options("/api/v1/devices")
                        .header("Origin", "https://unlisted.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
    }

    @Test
    void allowedOriginStillRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/api/v1/devices").header("Origin", "http://localhost:3000"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:3000"))
                .andExpect(header().string("Access-Control-Expose-Headers", "X-Request-Id"));
    }

    @Test
    void invalidSignatureAndExpiredTokensNeverReachIdentity() throws Exception {
        for (String token : List.of(token("different-test-signing-key-32-bytes", 300), token(SECRET, -300))) {
            mockMvc.perform(get("/api/v1/devices").header("Authorization", "Bearer " + token))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(access, deviceService);
    }

    @Test
    void validTokenCannotSetOwnershipOrServerManagedFieldsInTheBody() throws Exception {
        String token = token(SECRET, 300);
        when(access.profile(token)).thenReturn(new DeviceAccessClient.Profile(
                actor, "device@example.test", "ACTIVE", List.of("USER"), "VERIFIED", "INDIVIDUAL"));
        for (String body : List.of(
                "{\"deviceType\":\"Laptop\",\"ownerUserId\":\"" + actor + "\"}",
                "{\"deviceType\":\"Laptop\",\"status\":\"ARCHIVED\"}")) {
            mockMvc.perform(post("/api/v1/devices").header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(deviceService);
    }

    @Test
    void identityDependencyFailureReturns503() throws Exception {
        String token = token(SECRET, 300);
        when(access.profile(token)).thenThrow(new DeviceApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE", "Unavailable."));
        mockMvc.perform(get("/api/v1/devices").header("Authorization", "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("DEPENDENCY_UNAVAILABLE"));
        verifyNoInteractions(deviceService);
    }

    private String token(String key, long validSeconds) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject(actor.toString())
                .expirationTime(Date.from(Instant.now().plusSeconds(validSeconds))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        jwt.sign(new MACSigner(key));
        return jwt.serialize();
    }

    @Test
    void deviceApiRequiresAuthenticationAndReturnsStandardError() throws Exception {
        mockMvc.perform(get("/api/v1/devices"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.requestId").isNotEmpty())
                .andExpect(header().exists("X-Request-Id"));
    }
}
