package com.studymate.global.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("prod")
public class ProductionDatabaseConfigValidator {
    public ProductionDatabaseConfigValidator(
            @Value("${spring.datasource.url}") String url,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password
    ) {
        requireNotBlank(url, "spring.datasource.url");
        requireNotBlank(username, "spring.datasource.username");
        requireNotBlank(password, "spring.datasource.password");
    }

    private static void requireNotBlank(String value, String propertyName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(propertyName + " must not be blank in prod");
        }
    }
}
