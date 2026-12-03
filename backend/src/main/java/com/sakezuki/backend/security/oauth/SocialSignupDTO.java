package com.sakezuki.backend.security.oauth;

import java.io.Serial;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
public class SocialSignupDTO implements java.io.Serializable {
    @Serial
    private static final long serialVersionUID = -6010982638170064672L;

    private String provider,providerUserId,email,name;
}
