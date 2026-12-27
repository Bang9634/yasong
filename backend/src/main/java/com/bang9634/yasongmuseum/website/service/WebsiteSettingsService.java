package com.bang9634.yasongmuseum.website.service;

import com.bang9634.yasongmuseum.common.service.TransactionalFileOperations;
import com.bang9634.yasongmuseum.website.dto.ImageResponse;
import com.bang9634.yasongmuseum.website.dto.TextSettingResponse;
import com.bang9634.yasongmuseum.website.dto.UploadImageResponse;
import com.bang9634.yasongmuseum.website.entity.ImageType;
import com.bang9634.yasongmuseum.website.entity.WebsiteSettings;
import com.bang9634.yasongmuseum.website.repository.WebsiteSettingsRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class WebsiteSettingsService {

    private final WebsiteSettingsRepository websiteSettingsRepository;
    private final TransactionalFileOperations fileOperations;

    /**
     * Get image URL by image type
     * 
     * @param imageType Image type enum
     * @return Image response with URL and updatedAt
     */
    public ImageResponse getImage(ImageType imageType) {
        WebsiteSettings setting = websiteSettingsRepository.findBySettingKey(imageType.getSettingKey())
                .orElse(WebsiteSettings.builder()
                        .settingKey(imageType.getSettingKey())
                        .settingValue("")
                        .build());

        return ImageResponse.builder()
                .imageUrl(setting.getSettingValue())
                .updatedAt(setting.getUpdatedAt())
                .build();
    }

    /**
     * Upload image for specified type (Generic method)
     * 
     * @param file Multipart file to upload
     * @param imageType Image type enum
     * @return Upload response with URL and message
     */
    @Transactional
    public UploadImageResponse uploadImage(MultipartFile file, ImageType imageType) {
        // 1. Lock the existing setting row so concurrent uploads replace it one at a time
        WebsiteSettings setting = websiteSettingsRepository.findBySettingKeyForUpdate(imageType.getSettingKey())
                .orElse(WebsiteSettings.builder()
                        .settingKey(imageType.getSettingKey())
                        .description(imageType.getDescription())
                        .build());

        // 2. Store the new file; the previous one is removed only after the new URL is committed
        String imageUrl = fileOperations.replaceImage(
                setting.getSettingValue(),
                file,
                imageType.getSubDirectory(),
                imageType.getFilePrefix()
        );

        setting.updateValue(imageUrl);
        websiteSettingsRepository.save(setting);

        log.info("{} image uploaded successfully: {}", imageType.name(), imageUrl);

        return UploadImageResponse.builder()
                .imageUrl(imageUrl)
                .message(imageType.name() + " 이미지가 성공적으로 업로드되었습니다.")
                .build();
    }


    /**
     * Get text setting by key with full response
     * 
     * @param key Setting key (e.g., "museum_about", "artist_bio")
     * @return TextSettingResponse with key, value, and updatedAt
     */
    public TextSettingResponse getTextSettingWithDetails(String key) {
        WebsiteSettings setting = websiteSettingsRepository.findBySettingKey(key)
                .orElse(WebsiteSettings.builder()
                        .settingKey(key)
                        .settingValue("")
                        .build());

        return TextSettingResponse.builder()
                .key(setting.getSettingKey())
                .value(setting.getSettingValue())
                .updatedAt(setting.getUpdatedAt())
                .build();
    }

    /**
     * Get text setting by key
     * 
     * @param key Setting key (e.g., "museum_about", "artist_bio")
     * @return Setting value
     */
    public String getTextSetting(String key) {
        return websiteSettingsRepository.findBySettingKey(key)
                .map(WebsiteSettings::getSettingValue)
                .orElse("");
    }

    /**
     * Update text setting
     * 
     * @param key Setting key
     * @param value Setting value
     * @throws com.bang9634.yasongmuseum.common.exception.InvalidRequestException
     *         when the key is too long, names an image setting, or names a
     *         footer link setting and the value is not an http(s) URL or "-"
     */
    @Transactional
    public void updateTextSetting(String key, String value) {
        TextSettingRules.validate(key, value);

        WebsiteSettings setting = websiteSettingsRepository.findBySettingKey(key)
                .orElse(WebsiteSettings.builder()
                        .settingKey(key)
                        .build());

        setting.updateValue(value);
        websiteSettingsRepository.save(setting);

        log.info("Text setting updated: {} = {}", key, value);
    }
}
