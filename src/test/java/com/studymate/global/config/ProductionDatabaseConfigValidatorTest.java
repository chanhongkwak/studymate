package com.studymate.global.config;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.junit.jupiter.api.Assertions.*;

class ProductionDatabaseConfigValidatorTest {
    static Stream<Arguments> invalidSettings() {
        return Stream.of("url", "username", "password").flatMap(field ->
                Stream.of(null, "", " ", "\t", "\n").map(value -> Arguments.of(field, value)));
    }

    @ParameterizedTest
    @MethodSource("invalidSettings")
    void rejectsEachMissingOrBlankSetting(String field, String value) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> new ProductionDatabaseConfigValidator(
                        field.equals("url") ? value : "jdbc:postgresql://invalid/test",
                        field.equals("username") ? value : "test-user",
                        field.equals("password") ? value : "test-password"));
        assertEquals("spring.datasource." + field + " must not be blank in prod", exception.getMessage());
    }

    @Test
    void acceptsNonBlankSettingsWithoutConnectingToDatabase() {
        assertDoesNotThrow(() -> new ProductionDatabaseConfigValidator(
                "jdbc:postgresql://invalid/test", "test-user", "test-password"));
    }
}
