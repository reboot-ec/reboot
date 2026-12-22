package com.reboot.repair;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(RepairController.class)
@Import({RepairSecurity.class, RepairService.class})
class RepairControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtDecoder decoder;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    @MockBean RepairRepository repository;
    @MockBean Signals signals;

    @Test
    void missingCredentialsT01() throws Exception {
        mvc.perform(get("/api/v1/repairs").header("X-Request-Id", "test-1"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.requestId").value("test-1"));
        verifyNoInteractions(repository);
    }

    @Test
    void organizationalAccountCannotCreateT15() throws Exception {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("subject").build();
        when(decoder.decode("test")).thenReturn(jwt);
        when(directory.profile(jwt)).thenReturn(new RepairAccess.Actor(UUID.randomUUID(),
                "ORGANIZATIONAL", "VERIFIED", null));
        mvc.perform(post("/api/v1/repairs").header("Authorization", "Bearer test")
                .header("Idempotency-Key", UUID.randomUUID()).contentType("application/json")
                .content("""
                    {"deviceId":"%s","providerOrganizationId":"%s","problem":"Screen"}
                    """.formatted(UUID.randomUUID(), UUID.randomUUID())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verifyNoInteractions(repository, device);
    }

    @Test
    void invalidEvidenceFailsClosedT11() throws Exception {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "HS256").subject("subject").build();
        when(decoder.decode("test")).thenReturn(jwt);
        when(directory.profile(jwt)).thenThrow(new RepairException("DEPENDENCY_UNAVAILABLE"));
        mvc.perform(get("/api/v1/repairs").param("side","REQUESTER").header("Authorization","Bearer test"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(repository, device);
    }
}
