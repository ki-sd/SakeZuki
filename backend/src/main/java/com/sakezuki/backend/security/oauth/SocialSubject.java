package com.sakezuki.backend.security.oauth;

public final class SocialSubject {
    private SocialSubject() {}

    public static boolean isValid(String id) {
        return id != null && !id.isBlank() && id.codePointCount(0, id.length()) <= 100
                && id.codePoints().noneMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)
                        || c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE);
    }
}
