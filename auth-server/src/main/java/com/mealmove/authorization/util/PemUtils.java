package com.mealmove.authorization.util;

import org.springframework.core.io.Resource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public final class PemUtils {

    private PemUtils() {
    }

    /** Expects PKCS#8 ("BEGIN PRIVATE KEY"), which is what `openssl genpkey` produces. */
    public static RSAPrivateKey readPrivateKey(Resource resource) throws IOException, GeneralSecurityException {
        String pem = read(resource);
        if (!pem.contains("BEGIN PRIVATE KEY")) {
            throw new IllegalArgumentException(
                    "Private key must be PKCS#8 (-----BEGIN PRIVATE KEY-----). Generate it with: "
                            + "openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out private.pem");
        }
        return (RSAPrivateKey) KeyFactory.getInstance("RSA")
                .generatePrivate(new PKCS8EncodedKeySpec(decode(pem)));
    }

    public static RSAPublicKey readPublicKey(Resource resource) throws IOException, GeneralSecurityException {
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(decode(read(resource))));
    }

    /** Stable key id (JWT "kid") derived from the public key, so rotating keys changes it. */
    public static String keyId(RSAPublicKey key) throws GeneralSecurityException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getEncoded());
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static String read(Resource resource) throws IOException {
        return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static byte[] decode(String pem) {
        return Base64.getDecoder().decode(pem.replaceAll("-----(BEGIN|END)[A-Z ]+-----", "").replaceAll("\\s", ""));
    }
}
