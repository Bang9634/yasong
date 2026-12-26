package com.bang9634.yasongmuseum.common.config;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class ProductionConfigurationValidatorTest {
    private static final String TEST_KEY_PLACEHOLDER = "test-only-not-validated-here";

    private static StandardEnvironment environment(boolean production, Map<String, Object> properties) {
        StandardEnvironment environment = new StandardEnvironment();
        // Isolate from the runner's real environment variables (CI sets DB_* and JWT_SECRET).
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        environment.getPropertySources().addFirst(new MapPropertySource("test", properties));
        if (production) {
            environment.setActiveProfiles("prod");
        }
        return environment;
    }

    /** Same placeholders as application-prod.properties, without the variables being defined. */
    private static Map<String, Object> productionPlaceholders() {
        Map<String, Object> properties = new HashMap<>();
        properties.put("spring.datasource.username", "${DB_USERNAME}");
        properties.put("spring.datasource.password", "${DB_PASSWORD}");
        properties.put("jwt.secret", "${JWT_SECRET}");
        return properties;
    }

    @Test
    void productionWithoutCredentialsFailsAndNamesEveryMissingVariable() {
        var error = assertThrows(InvalidStartupConfigurationException.class,
            () -> ProductionConfigurationValidator.validate(environment(true, productionPlaceholders())));
        assertTrue(error.getMessage().contains("DB_USERNAME (spring.datasource.username)"), error.getMessage());
        assertTrue(error.getMessage().contains("DB_PASSWORD (spring.datasource.password)"), error.getMessage());
        assertTrue(error.getMessage().contains("JWT_SECRET (jwt.secret)"), error.getMessage());
    }

    @Test
    void productionWithOnlyTheUsernameMissingNamesOnlyThatVariable() {
        Map<String, Object> properties = productionPlaceholders();
        properties.put("DB_PASSWORD", "disposable-test-only");
        properties.put("JWT_SECRET", TEST_KEY_PLACEHOLDER);
        var error = assertThrows(InvalidStartupConfigurationException.class,
            () -> ProductionConfigurationValidator.validate(environment(true, properties)));
        assertTrue(error.getMessage().contains("DB_USERNAME"));
        assertFalse(error.getMessage().contains("DB_PASSWORD"));
        assertFalse(error.getMessage().contains("disposable-test-only"));
    }

    @Test
    void productionRejectsExplicitlyEmptyCredentials() {
        Map<String, Object> properties = productionPlaceholders();
        properties.put("DB_USERNAME", "ci");
        properties.put("DB_PASSWORD", "");
        properties.put("JWT_SECRET", " ");
        var error = assertThrows(InvalidStartupConfigurationException.class,
            () -> ProductionConfigurationValidator.validate(environment(true, properties)));
        assertTrue(error.getMessage().contains("DB_PASSWORD"));
        assertTrue(error.getMessage().contains("JWT_SECRET"));
        assertFalse(error.getMessage().contains("DB_USERNAME"));
    }

    @Test
    void productionWithAllValuesPasses() {
        Map<String, Object> properties = productionPlaceholders();
        properties.put("DB_USERNAME", "ci");
        properties.put("DB_PASSWORD", "disposable-test-only");
        properties.put("JWT_SECRET", TEST_KEY_PLACEHOLDER);
        assertDoesNotThrow(() -> ProductionConfigurationValidator.validate(environment(true, properties)));
    }

    @Test
    void otherProfilesAreNotAffected() {
        assertDoesNotThrow(() -> ProductionConfigurationValidator.validate(environment(false, productionPlaceholders())));
    }

    @Test
    void aSpringApplicationInTheProductionProfileFailsBeforeCreatingBeans() {
        SpringApplication application = new SpringApplication(EmptyConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        // A non-existent config name keeps application*.properties and the real env file out of the test.
        var error = assertThrows(InvalidStartupConfigurationException.class, () -> application.run(
            "--spring.config.name=production-configuration-validator-test",
            "--spring.profiles.active=prod",
            "--spring.datasource.password=disposable-test-only",
            "--jwt.secret=" + TEST_KEY_PLACEHOLDER).close());
        assertTrue(error.getMessage().contains("DB_USERNAME"), error.getMessage());
        assertFalse(error.getMessage().contains("disposable-test-only"));

        FailureAnalysis analysis = new InvalidStartupConfigurationFailureAnalyzer().analyze(error);
        assertNotNull(analysis);
        assertEquals(error.getMessage(), analysis.getDescription());
        assertTrue(analysis.getAction().contains("non-empty"));
    }

    @Configuration(proxyBeanMethods = false)
    static class EmptyConfiguration {
    }
}
