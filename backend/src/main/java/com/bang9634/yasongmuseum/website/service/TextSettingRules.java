package com.bang9634.yasongmuseum.website.service;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import com.bang9634.yasongmuseum.common.exception.InvalidRequestException;
import com.bang9634.yasongmuseum.common.validation.HttpUrls;
import com.bang9634.yasongmuseum.website.entity.ImageType;

/**
 * Key-dependent rules for text settings updated through
 * {@code PUT /api/management/website/{key}}.
 */
final class TextSettingRules {

    /** Matches {@code website_settings.setting_key VARCHAR(100)}. */
    static final int MAX_KEY_LENGTH = 100;

    /** Value the footer settings form stores for a link left without an address. */
    static final String EMPTY_LINK_PLACEHOLDER = "-";

    /** Settings rendered as external links in the site footer. */
    static final Set<String> LINK_KEYS = Set.of(
        "footer_facebook_url",
        "footer_instagram_url",
        "footer_youtube_url",
        "footer_kakao_url",
        "footer_privacy_policy_url",
        "footer_terms_url",
        "footer_location_link_url",
        "footer_recruit_url");

    /** Image settings are changed only through the image upload endpoint. */
    private static final Set<String> IMAGE_KEYS = Arrays.stream(ImageType.values())
        .map(ImageType::getSettingKey)
        .collect(Collectors.toUnmodifiableSet());

    private TextSettingRules() {
    }

    static void validate(String key, String value) {
        if (key == null || key.isBlank() || key.length() > MAX_KEY_LENGTH) {
            throw new InvalidRequestException(
                "설정 키는 1자 이상 " + MAX_KEY_LENGTH + "자 이하여야 합니다.");
        }
        if (IMAGE_KEYS.contains(key)) {
            throw new InvalidRequestException("이미지 설정은 이미지 업로드로만 변경할 수 있습니다.");
        }
        if (LINK_KEYS.contains(key)
                && !EMPTY_LINK_PLACEHOLDER.equals(value)
                && !HttpUrls.isHttpUrl(value)) {
            throw new InvalidRequestException(HttpUrls.MESSAGE);
        }
    }
}
