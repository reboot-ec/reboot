package com.reboot.repair;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

final class PageCursor {
    private final String scope;
    private final String secret;

    PageCursor(String secret, String scope) {
        this.secret = secret;
        this.scope = scope;
    }

    private byte[] sign(String value) {
        if (secret.length() < 32) throw new RepairException("DEPENDENCY_UNAVAILABLE");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal((scope + "|" + value).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    String encode(String value) {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        return encoder.encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "." + encoder.encodeToString(sign(value));
    }

    String decode(String cursor) {
        try {
            String[] parts = cursor.split("\\.", -1);
            if (parts.length != 2 || cursor.length() > 256) throw new RepairException("BAD_REQUEST");
            String value = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(sign(value), Base64.getUrlDecoder().decode(parts[1]))) {
                throw new RepairException("BAD_REQUEST");
            }
            return value;
        } catch (IllegalArgumentException invalid) {
            throw new RepairException("BAD_REQUEST");
        }
    }
}
