package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.bang9634.yasongmuseum.collection.dto.UpdateCollectionRequest;
import com.bang9634.yasongmuseum.collection.entity.ArtCollection;
import com.bang9634.yasongmuseum.collection.repository.CollectionRepository;
import com.bang9634.yasongmuseum.collection.service.CollectionService;
import com.bang9634.yasongmuseum.exhibition.dto.UpdateExhibitionRequest;
import com.bang9634.yasongmuseum.exhibition.entity.Exhibition;
import com.bang9634.yasongmuseum.exhibition.entity.ExhibitionType;
import com.bang9634.yasongmuseum.exhibition.repository.ExhibitionRepository;
import com.bang9634.yasongmuseum.exhibition.service.ExhibitionService;
import com.bang9634.yasongmuseum.photo.dto.PhotoRequest;
import com.bang9634.yasongmuseum.photo.entity.Photo;
import com.bang9634.yasongmuseum.photo.repository.PhotoRepository;
import com.bang9634.yasongmuseum.photo.service.PhotoService;
import com.bang9634.yasongmuseum.website.entity.ImageType;
import com.bang9634.yasongmuseum.website.exception.FileUploadException;
import com.bang9634.yasongmuseum.website.service.WebsiteSettingsService;

/** Verifies image replacement against real MySQL commits, rollbacks and row locks. */
@SpringBootTest(properties = {"spring.profiles.active=prod", "file.cleanup.scheduler-enabled=false"})
@EnabledIfEnvironmentVariable(named = "FILE_INTEGRATION_TESTS", matches = "true")
class ImageReplacementIntegrationTest {
    private static final Path UPLOADS = createUploadDirectory();
    private static final LocalDateTime START = LocalDateTime.of(2030, 1, 1, 0, 0);
    private static final String BIOGRAPHY_SECTIONS = "biography-sections";

    @Autowired ExhibitionService exhibitions;
    @Autowired ExhibitionRepository exhibitionRepository;
    @Autowired CollectionService collections;
    @Autowired CollectionRepository collectionRepository;
    @Autowired PhotoService photos;
    @Autowired PhotoRepository photoRepository;
    @Autowired WebsiteSettingsService websiteSettings;
    @Autowired PendingFileDeletions pending;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void requireDisposableDatabase(DynamicPropertyRegistry properties) {
        String url = System.getenv("DB_URL");
        if (url == null || !url.matches("jdbc:mysql://127\\.0\\.0\\.1:[0-9]+/(yasongmuseum_ci|yasong_file_test_[a-zA-Z0-9_]+)(\\?.*)?")) {
            throw new IllegalStateException("File integration tests require a loopback disposable test database.");
        }
        properties.add("file.upload.dir", UPLOADS::toString);
    }

    @BeforeEach
    void emptyUploadDirectory() throws IOException {
        // The directory is private to this test class, so every test starts without files.
        try (var paths = Files.walk(UPLOADS)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                if (!path.equals(UPLOADS)) Files.delete(path);
            }
        }
    }

    @AfterEach
    void cleanFixtures() {
        jdbc.update("DELETE FROM exhibitions WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM collections WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM photos WHERE title LIKE 'file-test-%'");
        jdbc.update("DELETE FROM website_settings WHERE setting_key IN (?, ?)", ImageType.BIOGRAPHY.getSettingKey(), BIOGRAPHY_SECTIONS);
        jdbc.update("DELETE FROM pending_file_deletions");
    }

    @Test
    void successfulReplacementKeepsThePreviousFileUntilTheQueuedDeletionIsDue() {
        String oldUrl = seedFile("exhibitions");
        Long id = seedExhibition(oldUrl);

        String newUrl = transactions.execute(status -> {
            String url = exhibitions.updateExhibition(id, exhibitionRequest("file-test-updated"), image("new.webp")).getImageUrl();
            assertTrue(exists(oldUrl), "Previous image must remain until the new reference is committed");
            return url;
        });

        assertEquals(newUrl, exhibitionImage(id));
        assertTrue(exists(oldUrl), "Deletion waits for the delete delay after commit");
        pending.processDue();
        assertTrue(exists(oldUrl), "A queued deletion is not processed before it is due");

        flushDeletions();

        assertFalse(exists(oldUrl));
        assertTrue(exists(newUrl));
    }

    @Test
    void biographyImagesUploadedInOneSaveSurviveWhenTheSectionsJsonReferencesThem() {
        // The biography editor uploads every section image under the same setting key, then saves
        // all URLs as JSON. Each upload queues the previous image, which the JSON still uses.
        String first = websiteSettings.uploadImage(image("a.webp"), ImageType.BIOGRAPHY).getImageUrl();
        String second = websiteSettings.uploadImage(image("b.webp"), ImageType.BIOGRAPHY).getImageUrl();
        websiteSettings.updateTextSetting(BIOGRAPHY_SECTIONS,
            "[{\"id\":1,\"imageUrl\":\"" + first + "\"},{\"id\":2,\"imageUrl\":\"" + second + "\"}]");

        flushDeletions();

        assertEquals(java.util.stream.Stream.of(fileName(first), fileName(second)).sorted().toList(),
            files(ImageType.BIOGRAPHY.getSubDirectory()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM pending_file_deletions", Integer.class));
    }

    @Test
    void rejectedImageKeepsThePreviousFileAndReference() {
        String oldUrl = seedFile("exhibitions");
        Long id = seedExhibition(oldUrl);

        assertThrows(FileUploadException.class, () ->
            exhibitions.updateExhibition(id, exhibitionRequest("file-test-updated"), image("payload.txt")));

        assertEquals(oldUrl, exhibitionImage(id));
        assertEquals(List.of(fileName(oldUrl)), files("exhibitions"));
    }

    @Test
    void truncatedWebpReplacementKeepsThePreviousFileAndReference() {
        String oldUrl = seedFile("exhibitions");
        Long id = seedExhibition(oldUrl);
        var truncated = new MockMultipartFile("image", "new.webp", "image/webp", UploadFixtures.truncatedWebp());

        assertThrows(FileUploadException.class, () ->
            exhibitions.updateExhibition(id, exhibitionRequest("file-test-updated"), truncated));

        assertEquals(oldUrl, exhibitionImage(id));
        assertEquals(List.of(fileName(oldUrl)), files("exhibitions"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM pending_file_deletions", Integer.class));
    }

    @Test
    void failedCommitKeepsThePreviousFileAndRemovesTheNewOne() {
        String oldUrl = seedFile("exhibitions");
        Long id = seedExhibition(oldUrl);
        String titleRejectedAtFlush = "file-test-" + "x".repeat(300);

        assertThrows(DataAccessException.class, () ->
            exhibitions.updateExhibition(id, exhibitionRequest(titleRejectedAtFlush), image("new.webp")));

        assertEquals(oldUrl, exhibitionImage(id));
        assertEquals(List.of(fileName(oldUrl)), files("exhibitions"));
    }

    @Test
    void rollbackAfterReplacementRestoresEveryDomainToItsPreviousFile() {
        String exhibitionUrl = seedFile("exhibitions");
        String collectionUrl = seedFile("collections");
        String photoUrl = seedFile("photos");
        String settingUrl = seedFile(ImageType.BIOGRAPHY.getSubDirectory());
        Long exhibitionId = seedExhibition(exhibitionUrl);
        Long collectionId = seedCollection(collectionUrl);
        Long photoId = seedPhoto(photoUrl);
        jdbc.update("INSERT INTO website_settings (setting_key, setting_value, description, created_at, updated_at) VALUES (?, ?, 'test', NOW(), NOW())",
            ImageType.BIOGRAPHY.getSettingKey(), settingUrl);

        transactions.executeWithoutResult(status -> {
            exhibitions.updateExhibition(exhibitionId, exhibitionRequest("file-test-updated"), image("a.webp"));
            collections.updateCollection(collectionId, collectionRequest(), image("b.webp"));
            photos.updatePhoto(photoId, new PhotoRequest("file-test-updated", "설명"), image("c.webp"));
            websiteSettings.uploadImage(image("d.webp"), ImageType.BIOGRAPHY);
            status.setRollbackOnly();
        });

        assertEquals(exhibitionUrl, exhibitionImage(exhibitionId));
        assertEquals(collectionUrl, jdbc.queryForObject("SELECT image_url FROM collections WHERE id = ?", String.class, collectionId));
        assertEquals(photoUrl, jdbc.queryForObject("SELECT image_url FROM photos WHERE id = ?", String.class, photoId));
        assertEquals(settingUrl, settingImage());
        assertEquals(List.of(fileName(exhibitionUrl)), files("exhibitions"));
        assertEquals(List.of(fileName(collectionUrl)), files("collections"));
        assertEquals(List.of(fileName(photoUrl)), files("photos"));
        assertEquals(List.of(fileName(settingUrl)), files(ImageType.BIOGRAPHY.getSubDirectory()));
    }

    @Test
    void committedReplacementOfEveryDomainLeavesOnlyTheNewFiles() {
        String collectionUrl = seedFile("collections");
        String photoUrl = seedFile("photos");
        String settingUrl = seedFile(ImageType.BIOGRAPHY.getSubDirectory());
        Long collectionId = seedCollection(collectionUrl);
        Long photoId = seedPhoto(photoUrl);
        jdbc.update("INSERT INTO website_settings (setting_key, setting_value, description, created_at, updated_at) VALUES (?, ?, 'test', NOW(), NOW())",
            ImageType.BIOGRAPHY.getSettingKey(), settingUrl);

        String newCollection = collections.updateCollection(collectionId, collectionRequest(), image("b.webp")).getImageUrl();
        String newPhoto = photos.updatePhoto(photoId, new PhotoRequest("file-test-updated", "설명"), image("c.webp")).getImageUrl();
        String newSetting = websiteSettings.uploadImage(image("d.webp"), ImageType.BIOGRAPHY).getImageUrl();
        flushDeletions();

        assertEquals(newSetting, settingImage());
        assertEquals(List.of(fileName(newCollection)), files("collections"));
        assertEquals(List.of(fileName(newPhoto)), files("photos"));
        assertEquals(List.of(fileName(newSetting)), files(ImageType.BIOGRAPHY.getSubDirectory()));
    }

    @Test
    void concurrentReplacementsAreSerializedAndLeaveOnlyTheLastCommittedFile() throws Exception {
        String oldUrl = seedFile("exhibitions");
        Long id = seedExhibition(oldUrl);
        CountDownLatch firstReplaced = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = executor.submit(() -> transactions.execute(status -> {
                String url = exhibitions.updateExhibition(id, exhibitionRequest("file-test-first"), image("first.webp")).getImageUrl();
                firstReplaced.countDown();
                await(releaseFirst);
                return url;
            }));
            assertTrue(firstReplaced.await(30, TimeUnit.SECONDS));

            Future<String> second = executor.submit(() ->
                exhibitions.updateExhibition(id, exhibitionRequest("file-test-second"), image("second.webp")).getImageUrl());
            Thread.sleep(500);
            assertFalse(second.isDone(), "Second replacement must wait for the first row lock");

            releaseFirst.countDown();
            String firstUrl = first.get(30, TimeUnit.SECONDS);
            String secondUrl = second.get(30, TimeUnit.SECONDS);

            assertEquals(secondUrl, exhibitionImage(id));
            flushDeletions();
            assertEquals(List.of(fileName(secondUrl)), files("exhibitions"));
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
        }
    }

    /** Makes every queued deletion due and runs the job the scheduler would run. */
    private void flushDeletions() {
        jdbc.update("UPDATE pending_file_deletions SET next_attempt_at = NOW() - INTERVAL 1 SECOND");
        pending.processDue();
    }

    private Long seedExhibition(String imageUrl) {
        return exhibitionRepository.save(Exhibition.builder()
            .title("file-test-" + UUID.randomUUID())
            .location("장소")
            .description("설명")
            .imageUrl(imageUrl)
            .type(ExhibitionType.GENERAL)
            .startDate(START)
            .endDate(START.plusDays(10))
            .build()).getId();
    }

    private Long seedCollection(String imageUrl) {
        return collectionRepository.save(ArtCollection.builder()
            .title("file-test-" + UUID.randomUUID())
            .year("2020")
            .size("10x10")
            .imageUrl(imageUrl)
            .description("설명")
            .artist("작가")
            .isPinned(false)
            .build()).getId();
    }

    private Long seedPhoto(String imageUrl) {
        return photoRepository.save(Photo.builder()
            .title("file-test-" + UUID.randomUUID())
            .imageUrl(imageUrl)
            .description("설명")
            .build()).getId();
    }

    private static UpdateExhibitionRequest exhibitionRequest(String title) {
        return new UpdateExhibitionRequest(title, "장소", "설명", ExhibitionType.GENERAL, START, START.plusDays(10));
    }

    private static UpdateCollectionRequest collectionRequest() {
        return new UpdateCollectionRequest("file-test-updated", "2020", "10x10", "설명", "작가", false);
    }

    private String exhibitionImage(Long id) {
        return jdbc.queryForObject("SELECT image_url FROM exhibitions WHERE id = ?", String.class, id);
    }

    private String settingImage() {
        return jdbc.queryForObject("SELECT setting_value FROM website_settings WHERE setting_key = ?",
            String.class, ImageType.BIOGRAPHY.getSettingKey());
    }

    private static String seedFile(String subDir) {
        String name = "seed-" + UUID.randomUUID() + ".webp";
        try {
            Files.createDirectories(UPLOADS.resolve(subDir));
            Files.write(UPLOADS.resolve(subDir).resolve(name), new byte[] {1});
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return "/uploads/" + subDir + "/" + name;
    }

    private static MockMultipartFile image(String name) {
        return UploadFixtures.webpUpload("image", name);
    }

    private static boolean exists(String url) {
        return Files.exists(UPLOADS.resolve(url.substring("/uploads/".length())));
    }

    private static String fileName(String url) {
        return url.substring(url.lastIndexOf('/') + 1);
    }

    private static List<String> files(String subDir) {
        try (var stream = Files.list(UPLOADS.resolve(subDir))) {
            return stream.map(path -> path.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the test to release the transaction");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static Path createUploadDirectory() {
        try {
            return Files.createTempDirectory("yasong-file-test-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
