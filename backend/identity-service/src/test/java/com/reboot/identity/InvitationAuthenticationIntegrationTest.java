package com.reboot.identity;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.reboot.identity.model.AuthProvider;
import com.reboot.identity.model.User;
import com.reboot.identity.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"invitation.issuer=https://issuer.test", "invitation.jwks-uri=https://issuer.test/keys",
        "invitation.audience=reboot-identity", "invitation.subject=service", "invitation.client-id=organization"})
@AutoConfigureMockMvc
class InvitationAuthenticationIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired RSAKey key;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IdentityServiceIntegrationTest.configureProperties(registry);
        registry.add("spring.datasource.url", () -> "jdbc:h2:mem:workload;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;INIT="
                + "CREATE DOMAIN IF NOT EXISTS auth_provider_enum AS VARCHAR(50)\\;"
                + "CREATE DOMAIN IF NOT EXISTS user_status_enum AS VARCHAR(50)\\;"
                + "CREATE DOMAIN IF NOT EXISTS client_type_enum AS VARCHAR(50)");
    }

    @TestConfiguration
    static class Keys {
        @Bean RSAKey signingKey() throws JOSEException {
            return new RSAKeyGenerator(2048).keyID("fixture").generate();
        }

        @Bean RestTemplateCustomizer mockKeys(RSAKey key) {
            return template -> MockRestServiceServer.bindTo(template).build()
                    .expect(requestTo("https://issuer.test/keys"))
                    .andRespond(withSuccess("{\"keys\":[" + key.toPublicJWK() + "]}", MediaType.APPLICATION_JSON));
        }
    }

    @Test
    @Transactional
    void onlyPinnedWorkloadCanReadEligibility() throws Exception {
        User target = new User();
        target.setUsername("target");
        target.setEmail("target@example.test");
        target.setFullName("Target");
        target.setAuthProvider(AuthProvider.LOCAL);
        target.setPasswordHash("fixture");
        target.verifyCategory("ORGANIZATIONAL");
        UUID id = users.saveAndFlush(target).getId();
        verify(id, "azp", "organization").andExpect(status().isOk())
                .andExpect(content().json("{\"eligible\":true}", true));
        verify(UUID.randomUUID(), "azp", "organization").andExpect(status().isOk())
                .andExpect(content().json("{\"eligible\":false}", true));
        for (String claim : new String[]{"sub", "azp", "scope", "aud"}) {
            verify(id, claim, "wrong").andExpect(status().isUnauthorized());
        }
        verify(id, "iss", "https://wrong.test").andExpect(status().isUnauthorized());
        verify(id, "exp", Date.from(Instant.now().minusSeconds(120))).andExpect(status().isUnauthorized());
        RSAKey other = new RSAKeyGenerator(2048).keyID(key.getKeyID()).generate();
        verify(id, "azp", "organization", other).andExpect(status().isUnauthorized());
    }

    private ResultActions verify(UUID id, String claim, Object value) throws Exception {
        return verify(id, claim, value, key);
    }

    private ResultActions verify(UUID id, String claim, Object value, RSAKey signer) throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer("https://issuer.test").subject("service")
                .audience("reboot-identity").claim("azp", "organization").claim("scope", "invitation:verify")
                .issueTime(Date.from(now.minusSeconds(150))).expirationTime(Date.from(now.plusSeconds(60)))
                .claim(claim, value).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(signer));
        return mvc.perform(post("/api/v1/internal/invitation-eligibility")
                .header("Authorization", "Bearer " + jwt.serialize()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"targetUserId\":\"" + id + "\"}"));
    }
}
