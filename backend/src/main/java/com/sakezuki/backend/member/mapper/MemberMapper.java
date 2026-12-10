package com.sakezuki.backend.member.mapper;

import com.sakezuki.backend.member.vo.MemberAuthorityVO;
import com.sakezuki.backend.member.vo.MemberVO;
import com.sakezuki.backend.member.vo.SocialAccountVO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.security.core.parameters.P;

import java.util.List;

@Mapper
public interface MemberMapper {
    public MemberVO findByEmail(@Param("email") String email);
    public List<MemberAuthorityVO> getAuthorities(@Param("memberNo") Long memberNo);
    public SocialAccountVO findSocialAccount(@Param("provider") String provider, @Param("providerUserId") String providerUserId);

    @org.apache.ibatis.annotations.Select("SELECT status FROM MEMBER WHERE no=#{member} FOR UPDATE")
    String lockStatus(Long member);

    public int insertMember(MemberVO member);
    @org.apache.ibatis.annotations.Select("SELECT EXISTS(SELECT 1 FROM SOCIAL_ACCOUNT WHERE member_no=#{member} AND no=#{connection})")
    boolean hasSocialConnection(@Param("member") Long member, @Param("connection") Long connection);

    public int insertSocialAccount(SocialAccountVO socialAccount);
    public int insertAuthority(@Param("memberNo") Long memberNo,@Param("authority") String authority);
    public int insertGrade(@Param("memberNo") Long memberNo,@Param("grade") String grade);
    public MemberVO findByNo(Long memberNo);
}
