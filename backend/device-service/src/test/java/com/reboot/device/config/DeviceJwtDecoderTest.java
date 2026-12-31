package com.reboot.device.config;

import com.reboot.common.security.AccessTokenDecoder;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

import static org.assertj.core.api.Assertions.*;

class DeviceJwtDecoderTest {
    @Test
    void verifiesRsaSignatureIssuerAudienceAndRequiredClaims() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        String issuer = "https://issuer.example.test";
        var decoder = AccessTokenDecoder.create("", true, issuer, "device",
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()), "JWT_SECRET");
        var claims = new JWTClaimsSet.Builder().subject("actor").issuer(issuer).audience("device")
                .expirationTime(Date.from(Instant.now().plusSeconds(120))).build();
        assertThat(decoder.decode(sign(pair.getPrivate(), claims)).getSubject()).isEqualTo("actor");
        String forged = sign(generator.generateKeyPair().getPrivate(), claims);
        assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
        for (var invalid : new JWTClaimsSet.Builder[]{
                new JWTClaimsSet.Builder(claims).issuer(issuer + "/other"),
                new JWTClaimsSet.Builder(claims).audience("other"),
                new JWTClaimsSet.Builder(claims).subject(" "),
                new JWTClaimsSet.Builder(claims).expirationTime(null)}) {
            String token = sign(pair.getPrivate(), invalid.build());
            assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
        }
    }

    private String sign(PrivateKey key, JWTClaimsSet claims) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
