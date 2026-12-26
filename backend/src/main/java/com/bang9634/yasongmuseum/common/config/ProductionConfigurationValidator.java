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

import com.bang9634.yasongmuseum.user.bootstrap.AdminBootstrapCommand;

/**
 * Fails fast when the production profile is missing required credentials.
 *
 * <p>Runs after config data has been loaded, before any bean (including the DataSource) is created.
 * Values are read exactly as the DataSource binding reads them: unresolvable placeholders are kept
 * literally, so a legitimate password such as {@code ${label}} is accepted. A setting is missing when
 * it is blank or still equals the repository placeholder (e.g. {@code ${DB_USERNAME}}) because the
 * variable is unset. Values are never logged.
 *
 * <p>The administrator bootstrap command does not issue tokens, so it is not required to provide
 * {@code JWT_SECRET}; its database credentials are still checked.
 */
public class ProductionConfigurationValidator implements EnvironmentPostProcessor, Ordered {
    static final String PRODUCTION_PROFILE = "prod";
    static final String JWT_PROPERTY = "jwt.secret";

    /** Spring property -> environment variable that supplies it in production. */
    private static final Map<String, String> REQUIRED = new LinkedHashMap<>();
    static {
        REQUIRED.put("spring.datasource.username", "DB_USERNAME");
        REQUIRED.put("spring.datasource.password", "DB_PASSWORD");
        REQUIRED.put(JWT_PROPERTY, "JWT_SECRET");
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        validate(environment);
    }

    static void validate(ConfigurableEnvironment environment) {
        if (!environment.acceptsProfiles(Profiles.of(PRODUCTION_PROFILE))) {
            return;
        }
        boolean adminBootstrap = environment.getPropertySources().contains(AdminBootstrapCommand.PROPERTY_SOURCE_NAME);
        List<String> missing = new ArrayList<>();
        REQUIRED.forEach((property, variable) -> {
            if (adminBootstrap && JWT_PROPERTY.equals(property)) {
                return;
            }
            String value = StartupProperties.bound(environment, property);
            if (value.isBlank() || value.equals(StartupProperties.placeholder(variable))) {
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

    @Override
    public int getOrder() {
        // After ConfigDataEnvironmentPostProcessor has loaded profile-specific files.
        return Ordered.LOWEST_PRECEDENCE;
    }
}
