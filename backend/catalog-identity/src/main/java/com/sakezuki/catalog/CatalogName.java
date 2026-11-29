package com.sakezuki.catalog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

public final class CatalogName {
    public static final String VERSION = "catalog-name-v1";
    private static final Pattern WHITESPACE = Pattern.compile("[\\p{javaWhitespace}\\p{javaSpaceChar}]+");

    private CatalogName() {}

    public static String normalize(String value) {
        if (value == null) return null;
        return WHITESPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC))
                .replaceAll(" ").strip().toLowerCase(Locale.ROOT);
    }

    public static byte[] key(String normalized) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest((VERSION + "\n" + normalized).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
