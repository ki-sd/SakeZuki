package com.sakezuki.backend.auth.service;

import com.sakezuki.backend.auth.AuthProperties;
import com.sakezuki.backend.auth.mapper.RefreshTokenMapper;
import com.sakezuki.backend.member.service.MemberService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RefreshTokenService {
    private final RefreshTokenMapper mapper;
    private final AuthProperties properties;
    private final MemberService members;
    private final SecureRandom random = new SecureRandom();
    public record Issued(Long memberNo, String rawToken, String familyId) {}
    public enum LoginMethod { PASSWORD, GOOGLE, NAVER, DEMO, LEGACY_UNKNOWN }

    public enum Revocation {
        SESSION_REVOKED, OTHER_SESSIONS_REVOKED, ALL_SESSIONS_REVOKED, PROVIDER_UNLINK,
        MEMBER_SUSPENSION, MEMBER_WITHDRAWAL, ADMIN_SESSION_REVOCATION, REFRESH_REUSE_DETECTED
    }

    public RefreshTokenMapper.Family currentFamily(String raw) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) return null;
        var token = mapper.findToken(hash(raw));
        if (token == null || token.used()) return null;
        var family = mapper.findFamily(token.familyId());
        return family != null && !family.revoked() && family.expiresAt() > Instant.now().getEpochSecond() ? family : null;
    }

    @Transactional
    public Issued issue(Long memberNo) {
        return issue(memberNo, LoginMethod.LEGACY_UNKNOWN, null, ClientDevice.UNKNOWN);
    }

    @Transactional
    public Issued issue(Long memberNo, LoginMethod method, Long connection, ClientDevice device) {
        return issue(memberNo, Instant.now().plus(properties.getRefreshExpiration()).getEpochSecond(), method, connection, device);
    }

    @Transactional
    public Issued issue(Long memberNo, long expiresAt, LoginMethod method, Long connection, ClientDevice device) {
        if (!"ACTIVE".equals(members.lockStatus(memberNo)))
            throw new org.springframework.security.authentication.DisabledException("사용할 수 없는 계정입니다.");
        String family = UUID.randomUUID().toString();
        mapper.insertFamily(family, memberNo, expiresAt, method.name(), connection, now(), device);
        return insert(memberNo, family);
    }

    // Replay revocation must commit even though the HTTP response is 401.
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public Issued rotate(String raw) {
        String hash = hash(raw);
        var token = mapper.findToken(hash);
        if (token == null) throw new InvalidRefreshTokenException();
        var owner = mapper.findFamily(token.familyId());
        if (owner == null || !"ACTIVE".equals(members.lockStatus(owner.memberNo())))
            throw new InvalidRefreshTokenException();
        var family = mapper.lockFamily(token.familyId());
        long now = now();
        if (family == null || family.revoked() || family.expiresAt() <= now)
            throw new InvalidRefreshTokenException();
        // Read again after acquiring the family lock: concurrent rotations serialize here.
        token = mapper.lockToken(hash);
        if (token == null) throw new InvalidRefreshTokenException();
        if (token.used()) {
            revokeFamilies(family.memberNo(), List.of(family.id()), Revocation.REFRESH_REUSE_DETECTED, null, now);
            throw new InvalidRefreshTokenException();
        }
        mapper.useToken(hash);
        mapper.refreshFamily(family.id(), now);
        return insert(family.memberNo(), family.id());
    }

    @Transactional
    public void revoke(String raw) {
        if (raw == null || raw.isBlank()) return;
        String hashed;
        try { hashed = hash(raw); }
        catch (InvalidRefreshTokenException ignored) { return; }
        var token = mapper.findToken(hashed);
        if (token != null) {
            var owner = mapper.findFamily(token.familyId());
            if (owner != null && members.lockStatus(owner.memberNo()) != null && mapper.lockFamily(owner.id()) != null)
                revokeFamilies(owner.memberNo(), List.of(owner.id()), Revocation.SESSION_REVOKED, null, now());
        }
    }

    // Callers already hold the MEMBER lock. Ordering IDs keeps bulk operations consistent.
    @Transactional(propagation = Propagation.MANDATORY)
    public int revokeFamilies(long member, List<String> ids, Revocation reason, String provider, long now) {
        int revoked = 0;
        for (String id : ids) {
            if (mapper.revokeFamily(id, now, reason.name()) == 1) {
                mapper.auditRevocation(member, reason.name(), provider, now, id);
                revoked++;
            }
        }
        return revoked;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean revokeByConnection(long member, long connection, String provider, String currentFamily) {
        long now = now();
        var targets = mapper.unlinkIds(member, connection, now);
        revokeFamilies(member, targets, Revocation.PROVIDER_UNLINK, provider, now);
        return targets.contains(currentFamily);
    }

    /** Internal status transition for the future member-administration flow. */
    @Transactional
    public void suspendMember(long member) {
        var status = members.lockStatus(member);
        if (!"ACTIVE".equals(status) && !"SUSPENDED".equals(status)) return;
        members.markSuspended(member);
        long now = now();
        revokeFamilies(member, mapper.activeIds(member, now), Revocation.MEMBER_SUSPENSION, null, now);
    }

    @Scheduled(fixedDelay = 86400000)
    public void cleanup() { mapper.deleteExpired(); }

    private static long now() { return Instant.now().getEpochSecond(); }

    private Issued insert(Long memberNo, String family) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        mapper.insertToken(hash(raw), family);
        return new Issued(memberNo, raw, family);
    }

    static String hash(String raw) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]{43}")) throw new InvalidRefreshTokenException();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
