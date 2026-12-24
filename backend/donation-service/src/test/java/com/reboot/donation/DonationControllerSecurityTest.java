package com.reboot.donation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static com.reboot.donation.DonationService.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(DonationController.class)
@Import({DonationSecurity.class,DonationService.class,LocalCommit.class})
class DonationControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtDecoder decoder;
    @MockBean Directory directory;
    @MockBean DeviceClient device;
    @MockBean PublicationClient publication;
    @MockBean DonationStore store;
    @MockBean DonationQueries queries;
    private static final String ROOT = "/api/v1/donations";
    private final Actor actor = new Actor(UUID.randomUUID(),UUID.randomUUID());

    @BeforeEach
    void profile() {
        when(decoder.decode("fixture")).thenReturn(Jwt.withTokenValue("fixture").header("alg","HS256")
                .subject(actor.userId().toString()).build());
        when(directory.actor(actor.organizationId())).thenReturn(actor);
        when(directory.profile(actor.userId())).thenReturn(new Profile("ACTIVE","VERIFIED","ORGANIZATIONAL",true));
        when(directory.membership(actor)).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","ADMIN"));
    }

    @Test
    void anonymousRequestsReturnCorrelatedUnauthorized() throws Exception {
        mvc.perform(get(ROOT).header("X-Request-Id","test-74")).andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Request-Id","test-74"))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.requestId").value("test-74"));
        verifyNoInteractions(store);
    }

    @Test
    void missingKeyAndInjectedOwnerAreRejectedBeforeWrites() throws Exception {
        String body = "{\"publicationId\":\""+UUID.randomUUID()+"\",\"purpose\":\"Lab\"}";
        mvc.perform(post(ROOT).header("Authorization","Bearer fixture")
                .param("organizationId",actor.organizationId().toString()).contentType("application/json").content(body))
                .andExpect(status().isBadRequest());
        mvc.perform(post(ROOT).header("Authorization","Bearer fixture").header("Idempotency-Key",UUID.randomUUID())
                .param("organizationId",actor.organizationId().toString()).contentType("application/json")
                .content(body.replace("}",",\"ownerId\":\"spoof\"}"))).andExpect(status().isBadRequest());
        verifyNoInteractions(store);
    }

    @Test
    void memberWithGlobalPrivilegesCannotConfirmReceipt() throws Exception {
        when(directory.membership(actor)).thenReturn(new Membership("INSTITUTION","ACTIVE","ACTIVE","MEMBER"));
        mvc.perform(post(ROOT+"/{id}/confirm-receipt",UUID.randomUUID()).header("Authorization","Bearer fixture")
                .header("Idempotency-Key",UUID.randomUUID()).param("organizationId",actor.organizationId().toString())
                .contentType("application/json").content("{\"expectedVersion\":3}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
        verifyNoInteractions(store,device,publication);
    }

    @Test
    void invalidPurposeCannotReachProviders() throws Exception {
        mvc.perform(post(ROOT).header("Authorization","Bearer fixture").header("Idempotency-Key",UUID.randomUUID())
                .param("organizationId",actor.organizationId().toString()).contentType("application/json")
                .content("{\"publicationId\":\""+UUID.randomUUID()+"\",\"purpose\":\"    \"}"))
                .andExpect(status().isUnprocessableEntity());
        verifyNoInteractions(store,device,publication);
    }
}
