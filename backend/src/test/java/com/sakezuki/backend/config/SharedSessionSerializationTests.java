package com.sakezuki.backend.config;

import com.sakezuki.backend.security.oauth.SocialLoginState;
import com.sakezuki.backend.security.oauth.SocialSignupDTO;
import org.junit.jupiter.api.Test;
import org.springframework.core.convert.ConversionFailedException;

import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class SharedSessionSerializationTests {
    private final org.springframework.core.convert.ConversionService converter = new BlueGreenConfig().springSessionConversionService();

    @Test
    void readsAndWritesThePreviousSlotWireFormat() throws Exception {
        assertEquals(0L, ObjectStreamClass.lookup(SocialLoginState.class).getSerialVersionUID());
        assertEquals(-6010982638170064672L, ObjectStreamClass.lookup(SocialSignupDTO.class).getSerialVersionUID());
        try (var input = getClass().getResourceAsStream("/blue-green/legacy-social-sessions.base64")) {
            assertNotNull(input);
            // Snapshot written by the unmodified af8e8ce classes on Java 21.
            var fixtures = new String(input.readAllBytes(), StandardCharsets.US_ASCII).lines()
                    .map(Base64.getDecoder()::decode).toList();
            assertEquals(2, fixtures.size());

            var signup = decode(fixtures.getFirst());
            assertNull(signup.memberNo());
            assertEquals(Instant.parse("2026-12-03T12:00:00Z"), signup.expiresAt());
            assertEquals("GOOGLE", signup.signup().getProvider());
            assertEquals("fixture-subject", signup.signup().getProviderUserId());
            assertEquals("fixture@example.test", signup.signup().getEmail());
            assertEquals("Fixture", signup.signup().getName());

            var login = decode(fixtures.getLast());
            assertEquals(42L, login.memberNo());
            assertNull(login.signup());
            assertEquals(signup.expiresAt(), login.expiresAt());

            // Identical streams also verify that the previous slot can read the new slot's bytes.
            assertArrayEquals(fixtures.getFirst(), converter.convert(signup, byte[].class));
            assertArrayEquals(fixtures.getLast(), converter.convert(login, byte[].class));

            var request = new org.springframework.mock.web.MockHttpServletRequest();
            var session = request.getSession();
            var fresh = new SocialLoginState(null, login.memberNo(), Instant.now().plusSeconds(60));
            session.setAttribute(SocialLoginState.KEY, fresh);
            assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> SocialLoginState.consumeLogin(request));
            session.setAttribute(SocialLoginState.KEY, fresh);
            session.setAttribute(SocialLoginState.CONNECTION_KEY, converter.convert(converter.convert(2L, byte[].class), Object.class));
            assertEquals(new SocialLoginState.Login(42L, 2L), SocialLoginState.consumeLogin(request));
            assertNull(session.getAttribute(SocialLoginState.CONNECTION_KEY));
        }
    }

    @Test
    void rejectsAnUnexpectedApplicationClass() {
        byte[] serialized = converter.convert(new UnexpectedAttribute("fixture"), byte[].class);
        assertThrows(ConversionFailedException.class, () -> converter.convert(serialized, Object.class));
    }

    private SocialLoginState decode(byte[] bytes) {
        return assertInstanceOf(SocialLoginState.class, converter.convert(bytes, Object.class));
    }

    private record UnexpectedAttribute(String value) implements Serializable {}
}
