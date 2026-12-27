package com.bang9634.yasongmuseum.common.validation;

import java.util.Locale;

/**
 * Shared rules for external links entered by administrators.
 *
 * <p>A value is accepted only when it is an absolute {@code http} or
 * {@code https} URL with a host, contains no whitespace or control
 * characters and fits the {@code VARCHAR(1000)} URL columns.
 */
public final class HttpUrls {

    /** Matches the {@code VARCHAR(1000)} URL columns such as {@code contests.announcement_url}. */
    public static final int MAX_LENGTH = 1000;

    public static final String MESSAGE =
        "URL은 http:// 또는 https://로 시작하는 1000자 이하의 주소여야 합니다.";

    private HttpUrls() {
    }

    /**
     * Returns whether {@code value} is an absolute http(s) URL within {@code maxLength}.
     * {@code null} is not accepted; callers decide whether a value is optional.
     */
    public static boolean isHttpUrl(String value, int maxLength) {
        if (value == null || value.isEmpty() || value.length() > maxLength) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || Character.isSpaceChar(c)) {
                return false;
            }
        }

        String lower = value.toLowerCase(Locale.ROOT);
        String rest;
        if (lower.startsWith("https://")) {
            rest = value.substring("https://".length());
        } else if (lower.startsWith("http://")) {
            rest = value.substring("http://".length());
        } else {
            return false;
        }

        int end = rest.length();
        for (char delimiter : new char[] {'/', '?', '#', '\\'}) {
            int index = rest.indexOf(delimiter);
            if (index >= 0 && index < end) {
                end = index;
            }
        }
        String authority = rest.substring(0, end);
        int userInfoEnd = authority.lastIndexOf('@');
        String hostAndPort = userInfoEnd >= 0 ? authority.substring(userInfoEnd + 1) : authority;
        String host = hostAndPort.startsWith("[")
            ? hostAndPort
            : hostAndPort.split(":", 2)[0];
        return !host.isEmpty();
    }

    public static boolean isHttpUrl(String value) {
        return isHttpUrl(value, MAX_LENGTH);
    }
}
