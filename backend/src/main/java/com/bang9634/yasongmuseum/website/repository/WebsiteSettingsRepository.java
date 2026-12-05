package com.bang9634.yasongmuseum.website.repository;

import com.bang9634.yasongmuseum.website.entity.WebsiteSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface WebsiteSettingsRepository extends JpaRepository<WebsiteSettings, Long> {

    Optional<WebsiteSettings> findBySettingKey(String settingKey);

    /** Locks an existing setting row so concurrent image uploads replace it one at a time. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM WebsiteSettings s WHERE s.settingKey = :settingKey")
    Optional<WebsiteSettings> findBySettingKeyForUpdate(@Param("settingKey") String settingKey);
}
