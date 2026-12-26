package com.bang9634.yasongmuseum.common.config;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/**
 * Reads startup settings the same way configuration-property binding does (for example the
 * DataSource): resolvable placeholders are expanded and unresolvable ones are kept literally.
 * Unlike {@link Environment#getProperty(String)} this never throws an exception whose message
 * quotes the raw value.
 */
public final class StartupProperties {
    private StartupProperties() {
    }

    /** The bound value, or an empty string when the property is not defined. */
    public static String bound(Environment environment, String property) {
        return Binder.get(environment).bind(property, String.class).orElse("");
    }

    /** {@code ${VARIABLE}}: what an unset variable leaves behind in the repository's profile files. */
    public static String placeholder(String variable) {
        return "${" + variable + "}";
    }
}
