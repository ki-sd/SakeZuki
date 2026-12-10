package com.sakezuki.backend.auth.service;

import com.sakezuki.backend.auth.dto.LoginRequestDTO;
import com.sakezuki.backend.auth.dto.LoginResponseDTO;
import com.sakezuki.backend.auth.dto.SocialSignupRequestDTO;
import com.sakezuki.backend.security.oauth.SocialSignupDTO;
import org.springframework.transaction.annotation.Transactional;

public interface AuthService {
    LoginResponseDTO login(LoginRequestDTO dto, ClientDevice device);
    LoginResponseDTO socialSignup(SocialSignupDTO signupInfo, SocialSignupRequestDTO dto, ClientDevice device);
    LoginResponseDTO socialLogin(Long memberNo, Long connectionNo, ClientDevice device);
    LoginResponseDTO emailSignup(com.sakezuki.backend.auth.dto.EmailSignupRequestDTO dto, ClientDevice device);
    LoginResponseDTO demoLogin(ClientDevice device);

    default LoginResponseDTO login(LoginRequestDTO dto) { return login(dto, ClientDevice.UNKNOWN); }
    @Transactional default LoginResponseDTO socialSignup(SocialSignupDTO signupInfo, SocialSignupRequestDTO dto) {
        return socialSignup(signupInfo, dto, ClientDevice.UNKNOWN);
    }
    @Transactional default LoginResponseDTO socialLogin(Long memberNo, Long connectionNo) {
        return socialLogin(memberNo, connectionNo, ClientDevice.UNKNOWN);
    }
    @Transactional default LoginResponseDTO emailSignup(com.sakezuki.backend.auth.dto.EmailSignupRequestDTO dto) {
        return emailSignup(dto, ClientDevice.UNKNOWN);
    }
    @Transactional default LoginResponseDTO demoLogin() { return demoLogin(ClientDevice.UNKNOWN); }
    LoginResponseDTO refresh(String refreshToken);
    void logout(String refreshToken);
}
