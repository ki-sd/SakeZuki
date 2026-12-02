package com.sakezuki.backend.auth.dto;

import lombok.Data;

@Data
public class SocialSignupRequestDTO {
    private String name, phone;
    private String termsVersion, privacyVersion;
    private boolean termsAccepted, privacyAccepted;
}
