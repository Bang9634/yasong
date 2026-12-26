package com.bang9634.yasongmuseum.common.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/** Prints a concise startup failure report instead of a bean-creation stack trace. */
public class InvalidStartupConfigurationFailureAnalyzer
        extends AbstractFailureAnalyzer<InvalidStartupConfigurationException> {

    @Override
    protected FailureAnalysis analyze(Throwable rootFailure, InvalidStartupConfigurationException cause) {
        return new FailureAnalysis(cause.getMessage(), cause.getAction(), null);
    }
}
