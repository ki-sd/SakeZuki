package com.sakezuki.backend.auth.service;

import com.sakezuki.backend.auth.dto.LoginRequestDTO;
import com.sakezuki.backend.auth.dto.LoginResponseDTO;
import com.sakezuki.backend.auth.service.RefreshTokenService.LoginMethod;
import com.sakezuki.backend.auth.dto.SocialSignupRequestDTO;
import com.sakezuki.backend.member.service.MemberService;
import com.sakezuki.backend.member.vo.MemberVO;
import com.sakezuki.backend.member.vo.SocialAccountVO;
import com.sakezuki.backend.security.CustomUserDetails;
import com.sakezuki.backend.security.CustomUserDetailsService;
import com.sakezuki.backend.security.jwt.JwtProperties;
import com.sakezuki.backend.security.jwt.JwtTokenProvider;
import com.sakezuki.backend.security.oauth.SocialSignupDTO;
import com.sakezuki.backend.security.oauth.NaverOAuth;
import com.sakezuki.backend.security.oauth.SocialSubject;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider jwtTokenProvider;
    private final JwtProperties jwtProperties;
    private final MemberService mService;
    private final CustomUserDetailsService userDetailsService;
    private final RefreshTokenService refreshTokens;
    private final com.sakezuki.backend.identity.IdentityProperties identityPolicy;
    private final com.sakezuki.backend.identity.IdentityTransactions verification;
    private final com.sakezuki.backend.credit.CreditTransactions credits;
    private final org.springframework.security.crypto.password.PasswordEncoder passwords;
    private final com.sakezuki.backend.auth.AuthProperties auth;
    private final com.sakezuki.backend.auth.SignupPolicy signupPolicy;
    private static final String DEMO_DOMAIN = "@demo.sakezuki.invalid";

    @Override
    public LoginResponseDTO login(LoginRequestDTO dto, ClientDevice device) {
        if (dto.getEmail() == null || dto.getEmail().isBlank() || dto.getEmail().length() > 255
                || dto.getPassword() == null || dto.getPassword().isBlank()
                || dto.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new IllegalArgumentException("이메일과 비밀번호를 확인해 주세요.");
        Authentication authentication= UsernamePasswordAuthenticationToken.unauthenticated(
                dto.getEmail(),dto.getPassword()
        );
        Authentication auth=authenticationManager.authenticate(authentication);
        CustomUserDetails userDetails=(CustomUserDetails) auth.getPrincipal();

        return issue(userDetails, LoginMethod.PASSWORD, null, device);
    }

    @Override
    @Transactional
    public LoginResponseDTO socialSignup(SocialSignupDTO signupInfo, SocialSignupRequestDTO dto, ClientDevice device) {
        signupPolicy.requireSocial(signupInfo.getProvider());
        if (!SocialSubject.isValid(signupInfo.getProviderUserId()))
            throw new IllegalArgumentException("소셜 회원 정보를 확인할 수 없습니다.");
        // Legacy Google required a verified email. Pending NAVER entries from earlier slots
        // can carry an unverified email, so discard it here as well as in the callback.
        String email = NaverOAuth.PROVIDER.equals(signupInfo.getProvider()) ? null : signupInfo.getEmail();
        if ((!signupPolicy.onboardingSignup() && email == null)
                || (email != null && (email.isBlank() || email.length() > 255)))
            throw new IllegalArgumentException("소셜 회원 정보를 확인할 수 없습니다.");
        MemberVO member = registration(email, dto);
        if (mService.findSocialAccount(signupInfo.getProvider(), signupInfo.getProviderUserId()) != null)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 가입된 소셜 계정입니다. 다시 로그인해 주세요.");
        SocialAccountVO newSocialAccount=new SocialAccountVO();
        newSocialAccount.setProvider(signupInfo.getProvider());
        newSocialAccount.setProviderUserId(signupInfo.getProviderUserId());

        member.setOnboardingSignup(signupPolicy.onboardingSignup());
        mService.createSocialMember(member,newSocialAccount);
        return finishSignup(member, dto, LoginMethod.valueOf(newSocialAccount.getProvider()), newSocialAccount.getNo(), device);
    }

    @Override
    @Transactional
    public LoginResponseDTO emailSignup(com.sakezuki.backend.auth.dto.EmailSignupRequestDTO dto, ClientDevice device) {
        signupPolicy.requireEmail();
        String email = dto.getEmail() == null ? "" : dto.getEmail().strip().toLowerCase(java.util.Locale.ROOT);
        if (email.length() > 255 || !email.matches("[^@\\s\\p{Cc}]+@[^@\\s\\p{Cc}]+\\.[^@\\s\\p{Cc}]+")
                || email.endsWith(DEMO_DOMAIN))
            throw new IllegalArgumentException("이메일 형식을 확인해 주세요.");
        var member = registration(email, dto);
        String password = dto.getPassword();
        if (password == null || password.isBlank() || password.codePointCount(0, password.length()) < 8
                || password.length() > 72 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72
                || password.indexOf(0) >= 0 || !password.equals(dto.getPasswordConfirmation()))
            throw new IllegalArgumentException("비밀번호는 8자 이상, UTF-8 72바이트 이하로 입력하고 확인해 주세요.");
        member.setPassword(passwords.encode(password));
        mService.createMember(member);
        return finishSignup(member, dto, LoginMethod.PASSWORD, null, device);
    }

    @Override
    @Transactional
    public LoginResponseDTO demoLogin(ClientDevice device) {
        if (!auth.isDemoLoginEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        long expires = java.time.Instant.now().plus(java.time.Duration.ofHours(24)).getEpochSecond();
        var member = new MemberVO();
        member.setName("체험 회원");
        member.setDemoExpiresAtEpoch(expires);
        member.setAccountClass("TEST");
        mService.createMember(member);
        var details = userDetailsService.loadUserByMemberNo(member.getNo());
        return response(details, refreshTokens.issue(member.getNo(), expires, LoginMethod.DEMO, null, device));
    }

    private MemberVO registration(String email, SocialSignupRequestDTO dto) {
        String name = dto.getName() == null ? "" : dto.getName().strip();
        if (name.isBlank() || name.length() > 50 || name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("이름을 확인해 주세요.");
        String phone = dto.getPhone();
        if (phone != null && !phone.isBlank()) {
            String normalizedPhone = phone.replaceAll("[() -]", "");
            if (phone.length() > 20 || !normalizedPhone.matches("\\+?[0-9]{7,15}"))
                throw new IllegalArgumentException("전화번호를 확인해 주세요.");
            phone = normalizedPhone;
        } else {
            phone = null;
        }
        if (!dto.isTermsAccepted() || !dto.isPrivacyAccepted()
                || !identityPolicy.getTermsVersion().equals(dto.getTermsVersion())
                || !identityPolicy.getPrivacyVersion().equals(dto.getPrivacyVersion()))
            throw new IllegalArgumentException("현재 이용약관과 개인정보 처리방침에 동의해 주세요.");
        if (email != null && (email.toLowerCase(java.util.Locale.ROOT).endsWith(DEMO_DOMAIN) || mService.getLoginData(email) != null))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 이메일입니다. 기존 계정으로 로그인해 주세요.");
        var member = new MemberVO();
        member.setAccountClass("GENERAL");
        member.setEmail(email);
        member.setName(name);
        member.setPhone(phone);
        return member;
    }

    private LoginResponseDTO finishSignup(MemberVO member, SocialSignupRequestDTO dto,
                                          LoginMethod method, Long connection, ClientDevice device) {
        verification.consent(member.getNo(), dto.getTermsVersion(), dto.getPrivacyVersion());
        if (member.isOnboardingSignup()) credits.initializeOnboardingAccount(member.getNo());
        else credits.grantInitial(member.getNo());
        return issue(userDetailsService.loadUserByMemberNo(member.getNo()), method, connection, device);
    }

    @Override
    @Transactional
    public LoginResponseDTO socialLogin(Long memberNo, Long connectionNo, ClientDevice device) {
        if (!"ACTIVE".equals(mService.lockStatus(memberNo)))
            throw new org.springframework.security.authentication.DisabledException("사용할 수 없는 계정입니다.");
        String provider = connectionNo == null ? null : mService.socialConnectionProvider(memberNo, connectionNo);
        if (provider == null)
            throw new org.springframework.security.authentication.BadCredentialsException("소셜 로그인 정보를 다시 확인해 주세요.");
        CustomUserDetails userDetails=userDetailsService.loadUserByMemberNo(memberNo);

        return issue(userDetails, LoginMethod.valueOf(provider), connectionNo, device);
    }

    private LoginResponseDTO issue(CustomUserDetails user, LoginMethod method, Long connection, ClientDevice device) {
        return response(user, refreshTokens.issue(user.getMemberNo(), method, connection, device));
    }

    private LoginResponseDTO response(CustomUserDetails user, RefreshTokenService.Issued refresh) {
        LoginResponseDTO result = new LoginResponseDTO(jwtTokenProvider.createAccessToken(user, refresh.familyId()),
                jwtProperties.getAccessTokenExpiration().getSeconds());
        result.setRefreshToken(refresh.rawToken());
        return result;
    }

    @Override
    public LoginResponseDTO refresh(String raw) {
        var issued = refreshTokens.rotate(raw);
        var member = mService.getLoginData(issued.memberNo());
        if (member != null && member.getDemoExpiresAtEpoch() != null && !auth.allowsDemo(member.getDemoExpiresAtEpoch()))
            throw new InvalidRefreshTokenException();
        return response(userDetailsService.loadUserByMemberNo(issued.memberNo()), issued);
    }

    @Override
    public void logout(String raw) { refreshTokens.revoke(raw); }
}
