package com.ecommerce.security;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {

    private static final long EXPIRATION_MS = 86_400_000L;

    @Test
    void shouldRejectSecretShorterThan32Bytes() {
        // 16 bytes: a plausible copy-paste mistake that HMAC-SHA256 cannot use safely.
        String weakSecret = Base64.getEncoder().encodeToString(new byte[16]);

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new JwtService(weakSecret, EXPIRATION_MS)
        );

        assertTrue(ex.getMessage().contains("at least 32 bytes"), ex.getMessage());
        assertTrue(ex.getMessage().contains("openssl rand -base64 32"), ex.getMessage());
    }

    @Test
    void shouldAcceptSecretOfExactly32Bytes() {
        String secret = Base64.getEncoder().encodeToString(new byte[32]);

        assertDoesNotThrow(() -> new JwtService(secret, EXPIRATION_MS));
    }
}
