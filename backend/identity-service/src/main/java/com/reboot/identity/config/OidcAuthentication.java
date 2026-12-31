package com.reboot.identity.config;

import com.reboot.identity.model.UserStatus;
import com.reboot.identity.repository.UserRepository;
import com.reboot.identity.service.LoginEmailNotifier;
import com.reboot.identity.service.OidcProfiles;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.client.RestTemplateBuilder;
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
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.cert.CertificateFactory;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HashSet;

@Component
@ConditionalOnProperty(name = "identity.oidc.enabled", havingValue = "true")
public class OidcAuthentication implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository users;
    private final LoginEmailNotifier notifications;
    private final OidcProfiles profiles;
    private final JwtDecoder decoder;

    @Value("${invitation.subject:}")
    private String workloadSubject = "";

    @Value("${invitation.client-id:}")
    private String workloadClient = "";

    public OidcAuthentication(UserRepository users, LoginEmailNotifier notifications, OidcProfiles profiles, RestTemplateBuilder http,
                              @Value("${identity.oidc.issuer}") String issuer,
                              @Value("${identity.oidc.jwk-set-uri}") String jwksUri,
                              @Value("${identity.oidc.public-key}") String publicKey,
                              @Value("${identity.oidc.audience}") String audience) {
        requireHttps(issuer, "identity.oidc.issuer");
        Assert.hasText(audience, "identity.oidc.audience must be configured");
        Assert.isTrue(StringUtils.hasText(jwksUri) != StringUtils.hasText(publicKey),
                "Configure exactly one OIDC key source: jwk-set-uri or public-key");
        this.users = users;
        this.notifications = notifications;
        this.profiles = profiles;

        decoder = buildDecoder(http, issuer, jwksUri, publicKey, audience);
    }

    static JwtDecoder buildDecoder(RestTemplateBuilder http, String issuer, String jwksUri,
                                   String publicKey, String audience) {
        requireHttps(issuer, "issuer");
        NimbusJwtDecoder jwtDecoder;
        if (StringUtils.hasText(jwksUri)) {
            requireHttps(jwksUri, "identity.oidc.jwk-set-uri");
            jwtDecoder = NimbusJwtDecoder.withJwkSetUri(jwksUri)
                    .restOperations(http.setConnectTimeout(Duration.ofSeconds(2))
                            .setReadTimeout(Duration.ofSeconds(3)).build()).build();
        } else {
            jwtDecoder = NimbusJwtDecoder.withPublicKey(parsePublicKey(publicKey)).build();
        }
        jwtDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                jwt -> jwt.getExpiresAt() != null && jwt.getAudience() != null && jwt.getAudience().contains(audience)
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                                "The token must have an expiration and the configured audience.", null))));
        return jwtDecoder;
    }

    JwtDecoder decoder() {
        return decoder;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String issuer = jwt.getClaimAsString("iss");
        if ((!workloadSubject.isBlank() && workloadSubject.equals(jwt.getSubject()))
                || (!workloadClient.isBlank() && workloadClient.equals(jwt.getClaimAsString("azp")))
                || java.util.Arrays.asList(String.valueOf(jwt.getClaims().get("scope")).split(" ")).contains("invitation:verify")) {
            throw new OAuth2AuthenticationException("invalid_token");
        }
        String subject = jwt.getSubject();
        if (!StringUtils.hasText(issuer) || !StringUtils.hasText(subject)) {
            throw new OAuth2AuthenticationException("invalid_token");
        }

        var user = users.findByOidcIdentity(issuer, subject)
                .orElseGet(() -> profiles.provision(jwt, issuer, subject));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new OAuth2AuthenticationException("invalid_token");
        }
        var authorities = new HashSet<SimpleGrantedAuthority>();
        user.getRoles().forEach(role -> {
            String name = role.getName();
            authorities.add(new SimpleGrantedAuthority(name.startsWith("ROLE_") ? name : "ROLE_" + name));
            role.getPermissions().forEach(permission ->
                    authorities.add(new SimpleGrantedAuthority(permission.getName())));
        });
        notifications.notifyOidcSession(issuer, jwt.getClaimAsString("sid"), user.getEmail(), user.getFullName());
        return UsernamePasswordAuthenticationToken.authenticated(user, null, authorities);
    }

    private static void requireHttps(String value, String property) {
        URI uri = URI.create(value);
        Assert.isTrue("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null,
                property + " must be an HTTPS URL");
    }

    private static RSAPublicKey parsePublicKey(String value) {
        try {
            byte[] der = Base64.getDecoder().decode(value);
            try {
                return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
            } catch (GeneralSecurityException notPublicKey) {
                var certificate = CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(der));
                if (certificate.getPublicKey() instanceof RSAPublicKey rsa) {
                    return rsa;
                }
                throw new IllegalArgumentException("The signing certificate must contain an RSA public key");
            }
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("identity.oidc.public-key must be a base64 RSA public key or X.509 certificate", ex);
        }
    }
}
