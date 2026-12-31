package com.reboot.device.config;

import java.util.UUID;

public record DevicePrincipal(UUID userId, String email, String accountCategory) {
}
