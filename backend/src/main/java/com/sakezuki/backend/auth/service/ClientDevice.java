package com.sakezuki.backend.auth.service;

import java.util.Locale;

public record ClientDevice(String browser, String operatingSystem) {
    public static final ClientDevice UNKNOWN = new ClientDevice("UNKNOWN", "UNKNOWN");

    public static ClientDevice classify(String userAgent) {
        if (userAgent == null || userAgent.length() > 512 || userAgent.codePoints().anyMatch(Character::isISOControl))
            return UNKNOWN;
        String ua = userAgent.toLowerCase(Locale.ROOT);
        return new ClientDevice(browser(ua), os(ua));
    }

    private static String browser(String ua) {
        if (ua.contains("edg/") || ua.contains("edga/") || ua.contains("edgios/")) return "EDGE";
        if (ua.contains("opr/") || ua.contains("opios/")) return "OPERA";
        if (ua.contains("samsungbrowser/")) return "SAMSUNG";
        if (ua.contains("firefox/") || ua.contains("fxios/")) return "FIREFOX";
        if (ua.contains("chrome/") || ua.contains("crios/")) return "CHROME";
        if (ua.contains("version/") && ua.contains("safari/")) return "SAFARI";
        return "UNKNOWN";
    }

    private static String os(String ua) {
        if (ua.contains("android")) return "ANDROID";
        if (ua.contains("iphone") || ua.contains("ipad") || ua.contains("ipod")) return "IOS";
        if (ua.contains("windows")) return "WINDOWS";
        if (ua.contains("cros ")) return "CHROMEOS";
        if (ua.contains("macintosh")) return "MACOS";
        if (ua.contains("linux")) return "LINUX";
        return "UNKNOWN";
    }
}
