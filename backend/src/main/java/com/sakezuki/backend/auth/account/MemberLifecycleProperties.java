package com.sakezuki.backend.auth.account;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("member-lifecycle")
public class MemberLifecycleProperties {
    private boolean withdrawalEnabled;
    private boolean adminEnabled;

    public boolean isWithdrawalEnabled() { return withdrawalEnabled; }
    public void setWithdrawalEnabled(boolean value) { withdrawalEnabled = value; }
    public boolean isAdminEnabled() { return adminEnabled; }
    public void setAdminEnabled(boolean value) { adminEnabled = value; }
}
