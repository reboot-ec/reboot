package com.reboot.identity.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.reboot.identity.model.User;
import com.reboot.identity.model.UserStatus;
import com.reboot.identity.repository.UserRepository;
import com.reboot.identity.service.LoginEmailNotifier;
import com.reboot.identity.service.OidcProfiles;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.web.client.MockRestServiceServer;

import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class OidcAuthenticationTest {
    private static final String ISSUER = "https://login.example.test/realms/reboot";
    private static final String JWKS = ISSUER + "/protocol/openid-connect/certs";
    private static final String SUBJECT = "keycloak-subject";
    private static final String AUDIENCE = "reboot-api";
    private static RSAKey signingKey;

    private final UserRepository users = mock(UserRepository.class);
    private final LoginEmailNotifier notifications = mock(LoginEmailNotifier.class);
    private final OidcProfiles profiles = mock(OidcProfiles.class);

    @BeforeAll
    static void generateKey() throws Exception {
        signingKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
    }

    @Test
    void resolvesExistingProfileAndNotifiesUsingTheVerifiedSession() throws Exception {
        var profile = new User();
        profile.setId(UUID.randomUUID());
        profile.setEmail("test@example.test");
        profile.setFullName("Test user");
        when(users.findByOidcIdentity(ISSUER, SUBJECT)).thenReturn(Optional.of(profile));
        var oidc = usingJwks();
        var jwt = oidc.decoder().decode(token(signingKey, ISSUER, AUDIENCE, Instant.now().plusSeconds(300)));

        assertEquals(profile.getId(), ((User) oidc.convert(jwt).getPrincipal()).getId());
        verify(notifications).notifyOidcSession(ISSUER, "test-session", profile.getEmail(), profile.getFullName());
    }

    @Test
    void validatesPinnedKeyIssuerAudienceAndExpiration() throws Exception {
        var oidc = usingPinnedKey();
        Instant future = Instant.now().plusSeconds(300);
        assertEquals(SUBJECT, oidc.decoder().decode(token(signingKey, ISSUER, AUDIENCE, future)).getSubject());
        RSAKey otherKey = new RSAKeyGenerator(2048).keyID("test-key").generate();
        for (String invalid : new String[]{
                token(otherKey, ISSUER, AUDIENCE, future),
                token(signingKey, "https://wrong.example.test", AUDIENCE, future),
                token(signingKey, ISSUER, "other-api", future),
                token(signingKey, ISSUER, AUDIENCE, Instant.now().minusSeconds(300)),
                token(signingKey, ISSUER, AUDIENCE, null)
        }) {
            assertThrows(JwtException.class, () -> oidc.decoder().decode(invalid));
        }
    }

    @Test
    void rejectsWhenProvisioningFailsAndWhenExistingProfileIsInactive() throws Exception {
        var oidc = usingPinnedKey();
        var jwt = oidc.decoder().decode(token(signingKey, ISSUER, AUDIENCE, Instant.now().plusSeconds(300)));
        when(profiles.provision(jwt, ISSUER, SUBJECT)).thenThrow(new OAuth2AuthenticationException("invalid_token"));
        assertThrows(OAuth2AuthenticationException.class, () -> oidc.convert(jwt));

        var profile = new User();
        profile.setStatus(UserStatus.INACTIVE);
        when(users.findByOidcIdentity(ISSUER, SUBJECT)).thenReturn(Optional.of(profile));
        assertThrows(OAuth2AuthenticationException.class, () -> oidc.convert(jwt));
    }

    private OidcAuthentication usingJwks() {
        var http = new RestTemplateBuilder().additionalCustomizers(template ->
                MockRestServiceServer.bindTo(template).build().expect(requestTo(JWKS))
                        .andRespond(withSuccess("{\"keys\":[" + signingKey.toPublicJWK() + "]}",
                                MediaType.APPLICATION_JSON)));
        return new OidcAuthentication(users, notifications, profiles, http, ISSUER, JWKS, "", AUDIENCE);
    }

    private OidcAuthentication usingPinnedKey() throws Exception {
        String key = Base64.getEncoder().encodeToString(signingKey.toRSAPublicKey().getEncoded());
        return new OidcAuthentication(users, notifications, profiles, new RestTemplateBuilder(), ISSUER, "", key, AUDIENCE);
    }

    private String token(RSAKey key, String issuer, String audience, Instant expiration) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(issuer).subject(SUBJECT)
                .audience(audience).claim("sid", "test-session");
        if (expiration != null) {
            claims.expirationTime(Date.from(expiration));
        }
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
