package com.reboot.common.security;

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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;

public final class AccessTokenDecoder {

    private AccessTokenDecoder() {
    }

    public static JwtDecoder create(String secret, boolean oidc, String issuer, String audience, String publicKey,
                                    String secretProperty) {
        NimbusJwtDecoder decoder;
        if (oidc) {
            URI issuerUri = URI.create(issuer);
            if (!"https".equals(issuerUri.getScheme()) || issuerUri.getHost() == null || audience.isBlank()) {
                throw new IllegalArgumentException("OIDC requires an HTTPS issuer and an audience.");
            }
            decoder = NimbusJwtDecoder.withPublicKey(RsaPublicKeys.parse(publicKey)).build();
        } else {
            if (secret.isBlank()) {
                return token -> {
                    throw new JwtException("JWT authentication is unconfigured.");
                };
            }
            byte[] key = secret.getBytes(StandardCharsets.UTF_8);
            if (key.length < 32) {
                throw new IllegalArgumentException(secretProperty + " requires at least 32 UTF-8 bytes.");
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
}
