package com.reboot.common.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AccessTokenDecoderTest {
    @Test
    void localValidationRequiresConfiguredKeySubjectAndExpiry() throws Exception {
        String key = UUID.randomUUID().toString();
        var decoder = AccessTokenDecoder.create(key, false, "", "", "", "TEST_SECRET");
        var valid = new JWTClaimsSet.Builder().subject("actor")
                .expirationTime(Date.from(Instant.now().plusSeconds(120))).build();
        String token = sign(valid, key);
        assertEquals("actor", decoder.decode(token).getSubject());
        assertThrows(JwtException.class, () -> decoder.decode(sign(valid, UUID.randomUUID().toString())));
        assertThrows(JwtException.class, () -> decoder.decode(sign(new JWTClaimsSet.Builder(valid)
                .expirationTime(new Date(0)).build(), key)));
        assertThrows(JwtException.class, () -> decoder.decode(sign(new JWTClaimsSet.Builder(valid)
                .subject(" ").build(), key)));
        assertThrows(JwtException.class, () -> AccessTokenDecoder.create("", false, "", "", "", "TEST_SECRET")
                .decode(token));
        assertThrows(IllegalArgumentException.class, () ->
                AccessTokenDecoder.create("short", false, "", "", "", "TEST_SECRET"));
    }

    @Test
    void prefixesOnlyUnqualifiedRoles() {
        var roles = RoleAuthorities.fromRoles(List.of("USER", "ROLE_ADMIN"));
        assertEquals(List.of("ROLE_USER", "ROLE_ADMIN"), roles.stream().map(r -> r.getAuthority()).toList());
    }

    private String sign(JWTClaimsSet claims, String key) throws Exception {
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        token.sign(new MACSigner(key));
        return token.serialize();
    }
}
