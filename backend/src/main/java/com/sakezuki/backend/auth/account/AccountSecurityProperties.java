package com.sakezuki.backend.auth.account;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("account-security")
public record AccountSecurityProperties(boolean enabled, boolean unlinkEnabled, boolean googleReauthenticationEnabled) {
    public String contract() {
        return "auth-next-07:v24:" + enabled + ":" + unlinkEnabled + ":" + googleReauthenticationEnabled;
    }
}
