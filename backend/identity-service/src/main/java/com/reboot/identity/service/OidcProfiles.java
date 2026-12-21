package com.reboot.identity.service;

import com.reboot.identity.model.User;
import com.reboot.identity.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.UUID;

@Service
public class OidcProfiles {
    private final UserRepository users;
    private final JdbcTemplate database;

    public OidcProfiles(UserRepository users, JdbcTemplate database) {
        this.users = users;
        this.database = database;
    }

    @Transactional
    public User provision(Jwt token, String issuer, String subject) {
        String email = token.getClaimAsString("email");
        String name = token.getClaimAsString("name");
        String username = token.getClaimAsString("preferred_username");
        if (!Boolean.TRUE.equals(token.getClaims().get("email_verified"))
                || !StringUtils.hasText(email) || email.trim().length() > 255
                || !StringUtils.hasText(name) || name.trim().length() > 255
                || !StringUtils.hasText(username) || username.trim().length() > 150) {
            throw new OAuth2AuthenticationException("invalid_token");
        }

        UUID id = UUID.randomUUID();
        int created = database.update("""
                INSERT INTO users (id, email, username, full_name, auth_provider, first_selection_eligible)
                VALUES (?, ?, ?, ?, 'OIDC', true)
                ON CONFLICT DO NOTHING
                """, id, email.trim().toLowerCase(Locale.ROOT), username.trim(), name.trim());
        if (created == 0) {
            return users.findByOidcIdentity(issuer, subject)
                    .orElseThrow(() -> new OAuth2AuthenticationException("invalid_token"));
        }

        int linked = database.update("""
                INSERT INTO oidc_user_links (user_id, issuer, subject)
                VALUES (?, ?, ?) ON CONFLICT (issuer, subject) DO NOTHING
                """, id, issuer, subject);
        if (linked == 0) {
            throw new OAuth2AuthenticationException("invalid_token");
        }
        database.update("""
                INSERT INTO user_roles (user_id, role_id)
                SELECT ?, id FROM roles WHERE name IN ('USER', 'ROLE_USER')
                ORDER BY CASE WHEN name = 'USER' THEN 0 ELSE 1 END LIMIT 1
                """, id);
        return users.findById(id).orElseThrow();
    }
}
