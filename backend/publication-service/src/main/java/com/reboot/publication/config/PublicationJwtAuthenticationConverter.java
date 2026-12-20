package com.reboot.publication.config;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import com.reboot.publication.exception.PublicationApiException;
import com.reboot.publication.service.PublicationAccessClient;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

final class PublicationJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final PublicationAccessClient access;
    private final boolean oidc;

    PublicationJwtAuthenticationConverter(PublicationAccessClient access, boolean oidc) {
        this.access = access;
        this.oidc = oidc;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        try {
            var profile = access.profile(jwt.getTokenValue());
            if (!oidc && !profile.id().equals(UUID.fromString(jwt.getSubject()))) {
                throw new BadCredentialsException("Invalid subject.");
            }
            var authorities = profile.roles().stream()
                    .map(role -> new SimpleGrantedAuthority(role.startsWith("ROLE_") ? role : "ROLE_" + role))
                    .toList();
            return new JwtAuthenticationToken(jwt, authorities, profile.id().toString()) {
                @Override
                public Object getPrincipal() {
                    return new PublicationPrincipal(profile.id());
                }
            };
        } catch (PublicationApiException | IllegalArgumentException failure) {
            throw new BadCredentialsException("Identity verification failed.", failure);
        }
    }
}
