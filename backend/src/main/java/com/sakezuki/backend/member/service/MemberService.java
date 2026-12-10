package com.sakezuki.backend.member.service;

import com.sakezuki.backend.member.vo.MemberVO;
import com.sakezuki.backend.member.vo.SocialAccountVO;

public interface MemberService {
    String lockStatus(Long member);
    void markSuspended(Long member);
    MemberVO getSessionMember(long member, String family);
    String socialConnectionProvider(Long member, Long connection);
    public MemberVO getLoginData(String email);
    public SocialAccountVO findSocialAccount(String provider,String providerUserId);
    Long createMember(MemberVO member);
    public Long createSocialMember(MemberVO member,SocialAccountVO socialAccount);
    public MemberVO getLoginData(Long memberNo);
}
