package com.sakezuki.backend.auth.dto;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class EmailSignupRequestDTO extends SocialSignupRequestDTO {
    private String email, password, passwordConfirmation;
}
