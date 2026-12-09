package com.sakezuki.backend.member.controller;

import com.sakezuki.backend.member.dto.MemberMeResponseDTO;
import com.sakezuki.backend.member.vo.MemberVO;
import com.sakezuki.backend.security.ActiveMemberFilter;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/user")
public class MemberController {

    @GetMapping("/me")
    public MemberMeResponseDTO me(@AuthenticationPrincipal Jwt jwt,
                                  @RequestAttribute(ActiveMemberFilter.CURRENT_MEMBER) MemberVO member,
                                  @RequestAttribute(ActiveMemberFilter.ONBOARDING_REQUIRED) boolean onboardingRequired) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        return new MemberMeResponseDTO(Long.valueOf(jwt.getSubject()), member.getEmail(), roles, onboardingRequired);
    }
}
