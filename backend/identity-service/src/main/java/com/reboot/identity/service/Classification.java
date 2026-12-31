package com.reboot.identity.service;

import com.reboot.identity.CategorySignals;
import com.reboot.identity.exception.ApiException;
import com.reboot.identity.repository.UserRepository;
import com.reboot.identity.dto.UserResponseDto;
import com.reboot.identity.service.impl.IdentityUserService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class Classification {
    private final UserRepository users;
    private final IdentityUserService profiles;

    public Classification(UserRepository users, IdentityUserService profiles) {
        this.users = users;
        this.profiles = profiles;
    }

    public static void requireCategory(String value) {
        if (!"INDIVIDUAL".equals(value) && !"ORGANIZATIONAL".equals(value)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CATEGORY", "Choose a valid account category.");
        }
    }

    @Transactional
    public UserResponseDto select(UUID id, String category) {
        requireCategory(category);
        if (users.selectOnce(id, category) != 1) {
            CategorySignals.record("selection", "deny", "ineligible");
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Selection is unavailable.");
        }
        CategorySignals.record("selection", "allow", "verified");
        return profiles.getMe(id);
    }
}
