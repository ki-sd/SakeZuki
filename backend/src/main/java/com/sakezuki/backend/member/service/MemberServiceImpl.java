package com.sakezuki.backend.member.service;

import com.sakezuki.backend.member.mapper.MemberMapper;
import com.sakezuki.backend.member.vo.MemberAuthorityVO;
import com.sakezuki.backend.member.vo.MemberVO;
import com.sakezuki.backend.member.vo.SocialAccountVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class MemberServiceImpl implements MemberService{
    private final MemberMapper mMapper;

    @Override
    public MemberVO getLoginData(String email) {
        MemberVO vo=mMapper.findByEmail(email);
        if(vo!=null) {
            List<MemberAuthorityVO> authorities = mMapper.getAuthorities(vo.getNo());
            vo.setAuthorities(authorities);
        }
        return vo;
    }

    @Override
    public MemberVO getLoginData(Long memberNo) {
        MemberVO vo=mMapper.findByNo(memberNo);

        if(vo!=null){
            List<MemberAuthorityVO> authorities=mMapper.getAuthorities(vo.getNo());
            vo.setAuthorities(authorities);
        }
        return vo;
    }

    @Override
    public String lockStatus(Long member) { return mMapper.lockStatus(member); }

    @Override
    public void markSuspended(Long member) { mMapper.markSuspended(member); }

    @Override
    public MemberVO getSessionMember(long member, String family) { return mMapper.findSessionMember(member, family); }

    @Override
    public String socialConnectionProvider(Long member, Long connection) {
        return mMapper.socialConnectionProvider(member, connection);
    }

    @Override
    public SocialAccountVO findSocialAccount(String provider, String providerUserId) {
        return mMapper.findSocialAccount(provider,providerUserId);
    }

    @Override
    @Transactional
    public Long createSocialMember(MemberVO member, SocialAccountVO socialAccount) {
        Long memberNo = createMember(member);
        socialAccount.setMemberNo(memberNo);
        mMapper.insertSocialAccount(socialAccount);
        return memberNo;
    }

    @Override
    @Transactional
    public Long createMember(MemberVO member) {
        mMapper.insertMember(member);
        Long no = member.getNo();
        mMapper.insertAuthority(no, "ROLE_USER");
        mMapper.insertGrade(no, "일반회원");
        return no;
    }

}
