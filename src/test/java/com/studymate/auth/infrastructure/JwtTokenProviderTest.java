package com.studymate.auth.infrastructure;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class JwtTokenProviderTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t", "\n"})
    void rejectsNullOrBlankSecret(String secret) {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new JwtTokenProvider(secret, 3600)
        );

        assertEquals("jwt.secret must not be blank", exception.getMessage());
    }

    @Test
    void rejectsBlankSecretEvenWhen32BytesLong() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new JwtTokenProvider(" ".repeat(32), 3600)
        );
    }

    @Test
    void rejectsSecretShorterThan32Bytes() {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new JwtTokenProvider("a".repeat(31), 3600)
        );

        assertEquals(
                "jwt.secret must be at least 32 bytes",
                exception.getMessage()
        );
    }

    @ParameterizedTest
    @ValueSource(ints = {32, 48, 64})
    void acceptsSecretWithSufficientBytes(int length) {
        assertDoesNotThrow(
                () -> new JwtTokenProvider("a".repeat(length), 3600)
        );
    }

    @Test
    void validatesUtf8ByteLengthRatherThanCharacterCount() {
        assertDoesNotThrow(
                () -> new JwtTokenProvider("가".repeat(11), 3600)
        );
    }
}
