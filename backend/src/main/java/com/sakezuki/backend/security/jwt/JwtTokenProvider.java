package com.sakezuki.backend.security.jwt;

import com.sakezuki.backend.security.CustomUserDetails;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Component;
import java.time.Instant;

@Component
@RequiredArgsConstructor
public class JwtTokenProvider {
    public static final String FAMILY_CLAIM = "refresh_family";
    private final JwtProperties jwtProperties;
    private final JwtEncoder jwtEncoder;

    public String createAccessToken(CustomUserDetails userDetails) {
        return createAccessToken(userDetails, null);
    }

    public String createAccessToken(CustomUserDetails userDetails, String family) {
        Instant now=Instant.now();
        var claims = JwtClaimsSet.builder()
                .issuer(jwtProperties.getIssuer())
                .subject(userDetails.getMemberNo().toString())
                .issuedAt(now)
                .expiresAt(now.plus(jwtProperties.getAccessTokenExpiration()))
                .claim("roles",userDetails.getAuthorities().stream()
                                                                .map(GrantedAuthority::getAuthority)
                                                                .toList());
        if (family != null) claims.claim(FAMILY_CLAIM, family);
        if (userDetails.getEmail() != null) claims.claim("email", userDetails.getEmail());
        return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims.build())).getTokenValue();
    }
}
