package com.bang9634.yasongmuseum.common.config;

/**
 * Signals configuration that must stop the application before it serves requests.
 * Messages describe the requirement only and must never contain configured values.
 */
public class InvalidStartupConfigurationException extends IllegalStateException {
    private final String action;

    public InvalidStartupConfigurationException(String description, String action) {
        super(description);
        this.action = action;
    }

    public String getAction() {
        return action;
    }
}
