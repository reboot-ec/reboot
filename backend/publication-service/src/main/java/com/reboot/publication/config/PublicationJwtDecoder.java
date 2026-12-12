package com.reboot.publication.config;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;

final class PublicationJwtDecoder {

    private PublicationJwtDecoder() {
    }

    static JwtDecoder create(String secret, boolean oidc, String issuer, String audience, String publicKey) {
        NimbusJwtDecoder decoder;
        if (oidc) {
            URI issuerUri = URI.create(issuer);
            if (!"https".equals(issuerUri.getScheme()) || issuerUri.getHost() == null || audience.isBlank()) {
                throw new IllegalArgumentException("OIDC requires an HTTPS issuer and an audience.");
            }
            decoder = NimbusJwtDecoder.withPublicKey(parseKey(publicKey)).build();
        } else {
            if (secret.isBlank()) {
                return token -> {
                    throw new JwtException("JWT authentication is unconfigured.");
                };
            }
            byte[] key = secret.getBytes(StandardCharsets.UTF_8);
            if (key.length < 32) {
                throw new IllegalArgumentException("PUBLICATION_JWT_SECRET requires at least 32 UTF-8 bytes.");
            }
            decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256"))
                    .macAlgorithm(MacAlgorithm.HS256).build();
        }

        var validators = new ArrayList<OAuth2TokenValidator<Jwt>>();
        validators.add(new JwtTimestampValidator(Duration.ZERO));
        if (oidc) {
            validators.add(new JwtIssuerValidator(issuer));
        }
        validators.add(token -> token.getExpiresAt() != null && token.getSubject() != null
                && !token.getSubject().isBlank()
                && (!oidc || (token.getAudience() != null && token.getAudience().contains(audience)))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token")));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(validators));
        return decoder;
    }

    private static RSAPublicKey parseKey(String value) {
        try {
            byte[] der = Base64.getDecoder().decode(value.trim());
            try {
                return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
            } catch (GeneralSecurityException notPublicKey) {
                return (RSAPublicKey) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(der)).getPublicKey();
            }
        } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException invalid) {
            throw new IllegalArgumentException("OIDC requires an RSA public key or X.509 certificate.");
        }
    }
}
