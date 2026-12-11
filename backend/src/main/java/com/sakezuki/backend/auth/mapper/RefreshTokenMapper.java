package com.sakezuki.backend.auth.mapper;

import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface RefreshTokenMapper {
    record Family(String id, Long memberNo, long expiresAt, boolean revoked) {}
    record Token(String tokenHash, String familyId, boolean used) {}
    record SessionInfo(String id, String loginMethod, Long createdAt, Long lastRefreshAt,
                       long expiresAt, String browser, String operatingSystem) {}

    @Insert("""
            INSERT INTO AUTH_TOKEN_FAMILY(id,member_no,expires_at_epoch,login_method,login_connection_no,
                                         created_at_epoch,browser,operating_system)
            VALUES(#{id},#{memberNo},#{expiresAt},#{method},#{connection},#{now},#{device.browser},#{device.operatingSystem})
            """)
    void insertFamily(@Param("id") String id, @Param("memberNo") Long memberNo, @Param("expiresAt") long expiresAt,
                      @Param("method") String method, @Param("connection") Long connection, @Param("now") long now,
                      @Param("device") com.sakezuki.backend.auth.service.ClientDevice device);

    @Insert("INSERT INTO AUTH_REFRESH_TOKEN(token_hash, family_id) VALUES(#{hash}, #{familyId})")
    void insertToken(@Param("hash") String hash, @Param("familyId") String familyId);

    @Select("SELECT token_hash, family_id, used FROM AUTH_REFRESH_TOKEN WHERE token_hash=#{hash}")
    Token findToken(String hash);

    @Select("SELECT token_hash, family_id, used FROM AUTH_REFRESH_TOKEN WHERE token_hash=#{hash} FOR UPDATE")
    Token lockToken(String hash);

    @Select("SELECT id, member_no, expires_at_epoch AS expires_at, revoked FROM AUTH_TOKEN_FAMILY WHERE id=#{id} FOR UPDATE")
    Family lockFamily(String id);

    @Select("SELECT id, member_no, expires_at_epoch AS expires_at, revoked FROM AUTH_TOKEN_FAMILY WHERE id=#{id}")
    Family findFamily(String id);

    @Update("UPDATE AUTH_REFRESH_TOKEN SET used=TRUE WHERE token_hash=#{hash}")
    void useToken(String hash);

    @Update("UPDATE AUTH_TOKEN_FAMILY SET last_refresh_at_epoch=#{now} WHERE id=#{id}")
    void refreshFamily(@Param("id") String id, @Param("now") long now);

    @Update("""
            UPDATE AUTH_TOKEN_FAMILY SET revoked=TRUE,revoked_at_epoch=#{now},revoke_reason=#{reason}
            WHERE id=#{id} AND revoked=FALSE AND expires_at_epoch>#{now}
            """)
    int revokeFamily(@Param("id") String id, @Param("now") long now, @Param("reason") String reason);

    @Select("""
            SELECT id,login_method,created_at_epoch AS created_at,last_refresh_at_epoch AS last_refresh_at,
                   expires_at_epoch AS expires_at,browser,operating_system
            FROM AUTH_TOKEN_FAMILY WHERE member_no=#{member} AND revoked=FALSE AND expires_at_epoch>#{now}
            ORDER BY COALESCE(last_refresh_at_epoch,created_at_epoch) DESC,id
            """)
    List<SessionInfo> listActive(@Param("member") long member, @Param("now") long now);

    @Select("""
            SELECT id FROM AUTH_TOKEN_FAMILY WHERE member_no=#{member} AND revoked=FALSE AND expires_at_epoch>#{now}
            ORDER BY id
            """)
    List<String> activeIds(@Param("member") long member, @Param("now") long now);

    @Select("""
            SELECT id FROM AUTH_TOKEN_FAMILY WHERE member_no=#{member} AND revoked=FALSE AND expires_at_epoch>#{now}
                AND (login_method='LEGACY_UNKNOWN' OR login_connection_no=#{connection}) ORDER BY id
            """)
    List<String> unlinkIds(@Param("member") long member, @Param("connection") long connection, @Param("now") long now);

    @Insert("""
            INSERT INTO ACCOUNT_SECURITY_AUDIT(member_no,operation,provider,outcome,event_epoch,session_id)
            VALUES(#{member},#{operation},#{provider},'SUCCESS',#{now},#{id})
            """)
    void auditRevocation(@Param("member") long member, @Param("operation") String operation,
                         @Param("provider") String provider, @Param("now") long now, @Param("id") String id);

    @Delete("DELETE FROM AUTH_TOKEN_FAMILY WHERE expires_at_epoch < UNIX_TIMESTAMP()")
    void deleteExpired();
}
