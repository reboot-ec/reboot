package com.reboot.publication.config;

import java.util.UUID;

public record PublicationPrincipal(UUID userId, String accountCategory) {
}
