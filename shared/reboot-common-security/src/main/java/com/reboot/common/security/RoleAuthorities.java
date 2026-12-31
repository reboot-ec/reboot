package com.reboot.common.security;

import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.List;

public final class RoleAuthorities {
    private RoleAuthorities() {}

    public static List<SimpleGrantedAuthority> fromRoles(List<String> roles) {
        return roles.stream()
                .map(role -> new SimpleGrantedAuthority(role.startsWith("ROLE_") ? role : "ROLE_" + role))
                .toList();
    }
}
