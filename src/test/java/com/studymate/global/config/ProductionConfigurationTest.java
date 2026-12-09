package com.studymate.global.config;

import com.studymate.auth.infrastructure.JwtTokenProvider;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

/** Loads real profile YAML, but registers no datasource, JPA, server or scheduler. */
class ProductionConfigurationTest {
    private static final String SECRET = "test-only-key-012345678901234567890123456789";

    private Map<String, Object> settings() {
        return new HashMap<>(Map.of("DB_URL", "jdbc:postgresql://invalid/test",
                "DB_USERNAME", "test-user", "DB_PASSWORD", "test-password",
                "JWT_SECRET", SECRET));
    }

    private ApplicationContextRunner runner(String profile, Map<String, Object> values) {
        return new ApplicationContextRunner().withInitializer(context -> {
            var environment = context.getEnvironment();
            // Real machine environment/secrets must not rescue missing-setting cases.
            environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
            var properties = new HashMap<String, Object>(values);
            properties.put("spring.profiles.active", profile);
            properties.put("spring.config.location", "classpath:/application.yaml");
            environment.getPropertySources().addFirst(new MapPropertySource("isolated-test-input", properties));
            new ConfigDataApplicationContextInitializer().initialize(context);
        }).withUserConfiguration(ValidationOnly.class);
    }

    @Configuration(proxyBeanMethods = false)
    @Import({ProductionDatabaseConfigValidator.class, JwtTokenProvider.class})
    static class ValidationOnly {
        @Bean
        static PropertySourcesPlaceholderConfigurer placeholders() {
            return new PropertySourcesPlaceholderConfigurer();
        }
    }

    @Test
    void prodLoadsExternalSettingsAndValidatesWithoutDatabaseConnection() {
        runner("prod", settings()).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ProductionDatabaseConfigValidator.class)
                    .hasSingleBean(JwtTokenProvider.class).doesNotHaveBean(DataSource.class);
            var environment = context.getEnvironment();
            assertThat(environment.getProperty("spring.datasource.url")).isEqualTo("jdbc:postgresql://invalid/test");
            assertThat(environment.getProperty("spring.datasource.username")).isEqualTo("test-user");
            assertThat(environment.getProperty("spring.datasource.password")).isEqualTo("test-password");
            assertThat(environment.getProperty("jwt.secret")).isEqualTo(SECRET);
            assertThat(environment.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
            assertThat(context.getBean(JwtTokenProvider.class).getAccessTokenExpirationSeconds()).isEqualTo(3600);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"DB_URL", "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET"})
    void missingRequiredVariableFailsContext(String variable) {
        var values = settings();
        values.remove(variable);
        runner("prod", values).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining(variable);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"DB_URL", "DB_USERNAME", "DB_PASSWORD", "JWT_SECRET"})
    void blankRequiredVariableFailsContext(String variable) {
        var values = settings();
        values.put(variable, " ");
        runner("prod", values).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining("must not be blank");
        });
    }

    @Test
    void shortJwtKeyFailsContext() {
        var values = settings(); values.put("JWT_SECRET", "a".repeat(31));
        runner("prod", values).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasRootCauseMessage("jwt.secret must be at least 32 bytes");
        });
    }

    @Test
    void localDoesNotActivateProductionValidator() {
        runner("local", Map.of("JWT_SECRET", SECRET, "POSTGRES_PASSWORD", "local-test-only"))
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(ProductionDatabaseConfigValidator.class)
                            .doesNotHaveBean(DataSource.class);
                    assertThat(context.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("update");
                });
    }
}
