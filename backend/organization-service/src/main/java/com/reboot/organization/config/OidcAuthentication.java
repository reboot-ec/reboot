package com.reboot.organization.config;

import com.reboot.organization.service.IdentityProfileClient;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

@Component
@ConditionalOnProperty(name = "organization.oidc.enabled", havingValue = "true")
public class OidcAuthentication implements Converter<Jwt, AbstractAuthenticationToken> {
    private final JwtDecoder decoder;
    private final IdentityProfileClient profiles;

    public OidcAuthentication(@Value("${organization.oidc.issuer}") String issuer,
                              @Value("${organization.oidc.audience}") String audience,
                              @Value("${organization.oidc.public-key}") String publicKey,
                              IdentityProfileClient profiles) {
        Assert.isTrue("https".equals(URI.create(issuer).getScheme()) && URI.create(issuer).getHost() != null,
                "Organization OIDC issuer must use HTTPS.");
        Assert.hasText(audience, "Organization OIDC audience is required.");
        Assert.hasText(publicKey, "Organization OIDC public key is required.");
        this.profiles = profiles;

        NimbusJwtDecoder jwt = NimbusJwtDecoder.withPublicKey(parseKey(publicKey)).build();
        jwt.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
                token -> token.getExpiresAt() != null && token.getAudience() != null
                        && token.getAudience().contains(audience)
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
        decoder = jwt;

    }

    JwtDecoder decoder() {
        return decoder;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt token) {
        IdentityProfileClient.IdentityProfile profile;
        try {
            profile = profiles.resolve(token.getTokenValue());
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden rejected) {
            throw new OAuth2AuthenticationException("invalid_token");
        } catch (RestClientException | CallNotPermittedException unavailable) {
            throw new OAuth2AuthenticationException("identity_unavailable");
        }
        if (!"ACTIVE".equals(profile.status())) throw new OAuth2AuthenticationException("invalid_token");
        var authorities = profile.roles().stream()
                .map(role -> new SimpleGrantedAuthority(role.startsWith("ROLE_") ? role : "ROLE_" + role))
                .toList();
        return UsernamePasswordAuthenticationToken.authenticated(
                new JwtPrincipal(profile.id(), profile.email()), null, authorities);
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
            throw new IllegalArgumentException("Organization OIDC public key must be an RSA key or X.509 certificate.", invalid);
        }
    }

}
