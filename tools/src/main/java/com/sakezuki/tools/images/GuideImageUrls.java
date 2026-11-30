package com.sakezuki.tools.images;

import java.net.URI;
import java.util.regex.Pattern;

/** Converts the exact legacy path shape observed in V2 into review candidates. */
public final class GuideImageUrls {
    private static final String ORIGIN = "https://sake-guide.com";
    private static final Pattern LEGACY = Pattern.compile("/images/sake/main/big_([A-Za-z0-9_-]+\\.[A-Za-z0-9]+)");

    private GuideImageUrls() {}

    public record Candidates(URI preferred, URI fallback) {}

    public static Candidates candidates(URI legacy, long sourceId) {
        if (legacy == null || sourceId <= 0 || !"https".equalsIgnoreCase(legacy.getScheme())
                || !"sake-guide.com".equalsIgnoreCase(legacy.getHost()) || legacy.getPort() != -1
                || legacy.getRawUserInfo() != null || legacy.getRawQuery() != null || legacy.getRawFragment() != null) {
            throw new IllegalArgumentException("invalid_legacy_guide_image_url");
        }
        var filename = LEGACY.matcher(legacy.getRawPath());
        if (!filename.matches()) throw new IllegalArgumentException("invalid_legacy_guide_image_path");
        String path = "/products/" + sourceId + "/" + filename.group(1);
        return new Candidates(URI.create(ORIGIN + "/img/w=800" + path), URI.create(ORIGIN + "/img/w=400" + path));
    }
}
