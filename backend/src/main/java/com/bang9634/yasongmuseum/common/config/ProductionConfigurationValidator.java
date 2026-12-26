package com.bang9634.yasongmuseum.common.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

/**
 * Fails fast when the production profile is missing required credentials.
 *
 * <p>Runs after config data has been loaded, before any bean (including the DataSource) is created.
 * Property binding would otherwise pass an unresolved {@code ${DB_USERNAME}} placeholder through
 * as a literal user name, so presence is checked here explicitly. Values are never logged.
 */
public class ProductionConfigurationValidator implements EnvironmentPostProcessor, Ordered {
    static final String PRODUCTION_PROFILE = "prod";

    /** Spring property -> environment variable that supplies it in production. */
    private static final Map<String, String> REQUIRED = new LinkedHashMap<>();
    static {
        REQUIRED.put("spring.datasource.username", "DB_USERNAME");
        REQUIRED.put("spring.datasource.password", "DB_PASSWORD");
        REQUIRED.put("jwt.secret", "JWT_SECRET");
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        validate(environment);
    }

    static void validate(ConfigurableEnvironment environment) {
        if (!environment.acceptsProfiles(Profiles.of(PRODUCTION_PROFILE))) {
            return;
        }
        List<String> missing = new ArrayList<>();
        REQUIRED.forEach((property, variable) -> {
            if (!hasText(environment, property)) {
                missing.add(variable + " (" + property + ")");
            }
        });
        if (!missing.isEmpty()) {
            throw new InvalidStartupConfigurationException(
                "Production configuration is incomplete. Missing or empty: " + String.join(", ", missing) + ".",
                "Set each listed variable to a non-empty value in the production environment file "
                    + "(see backend/.env.example and deployment/guides/production.md) and restart the service.");
        }
    }

    private static boolean hasText(ConfigurableEnvironment environment, String property) {
        try {
            String value = environment.getProperty(property);
            return value != null && !value.isBlank();
        } catch (IllegalArgumentException unresolvedPlaceholder) {
            return false;
        }
    }

    @Override
    public int getOrder() {
        // After ConfigDataEnvironmentPostProcessor has loaded profile-specific files.
        return Ordered.LOWEST_PRECEDENCE;
    }
}
