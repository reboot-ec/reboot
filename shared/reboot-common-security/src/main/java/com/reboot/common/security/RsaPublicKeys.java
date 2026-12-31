package com.reboot.common.security;

import java.io.ByteArrayInputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.cert.CertificateFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public final class RsaPublicKeys {
    private RsaPublicKeys() {}

    public static RSAPublicKey parse(String value) {
        try {
            byte[] der = Base64.getDecoder().decode(value.trim());
            try {
                return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
            } catch (GeneralSecurityException notPublicKey) {
                return (RSAPublicKey) CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(der)).getPublicKey();
            }
        } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException invalid) {
            throw new IllegalArgumentException("OIDC requires an RSA public key or X.509 certificate.");
        }
    }
}
