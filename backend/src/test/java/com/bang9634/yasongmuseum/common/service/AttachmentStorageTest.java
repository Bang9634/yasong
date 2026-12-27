package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

class AttachmentStorageTest {
    @TempDir Path uploads;

    private JdbcTemplate jdbc;
    private AttachmentStorage attachments;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        attachments = new AttachmentStorage(new UploadStoragePaths(uploads.toString()), jdbc);
    }

    @Test
    void ordinaryImagesArePubliclyServable() throws IOException {
        assertTrue(attachments.isPubliclyServable(file("notice_content/notice-content-1.png")));
        assertTrue(attachments.isPubliclyServable(file("contests/contest-1.png")));
    }

    @Test
    void attachmentNamedFilesAreNotServableInAnyDirectory() throws IOException {
        assertFalse(attachments.isPubliclyServable(file("notices/notice-attachment-1.pdf")));
        assertFalse(attachments.isPubliclyServable(file("contests/contest-attachment-1.pdf")));
        assertFalse(attachments.isPubliclyServable(file("hero/Contest-Attachment-1.png")));
    }

    @Test
    void filesUnderThePrivateDirectoryAreNotServable() throws IOException {
        assertFalse(attachments.isPubliclyServable(file("private/notices/guide.png")));
        assertFalse(attachments.isPubliclyServable(file("private/other.png")));
    }

    @Test
    void aFileRecordedAsAnAttachmentIsNotServableWhateverItsName() throws IOException {
        Path file = file("notices/older-name.pdf");
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("/older-name.pdf"), eq("/older-name.pdf"),
            eq("/older-name.pdf"), eq("/older-name.pdf"))).thenReturn(true);

        assertFalse(attachments.isPubliclyServable(file));
    }

    @Test
    void aFileInAFormerAttachmentDirectoryThatCannotBeCheckedIsNotServable() throws IOException {
        failRecordLookup();

        assertFalse(attachments.isPubliclyServable(file("notices/older-name.pdf")));
        assertFalse(attachments.isPubliclyServable(file("Contests/contest-1.png")));
    }

    @Test
    void imagesOutsideTheFormerAttachmentDirectoriesAreServedWithoutARecordLookup() throws IOException {
        failRecordLookup();

        for (String relative : new String[] {
                "exhibitions/exhibition-1.webp", "collections/collection-1.png",
                "photos/photo-1.jpg", "hero/hero-1.png", "notice_content/notice-content-1.png"}) {
            assertTrue(attachments.isPubliclyServable(file(relative)), relative);
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void aLinkIntoAFormerAttachmentDirectoryIsCheckedAgainstTheRecords() throws IOException {
        Path target = file("notices/older-name.pdf");
        Path link = Files.createDirectories(uploads.resolve("exhibitions")).resolve("poster.pdf");
        Files.createSymbolicLink(link, target);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq("/older-name.pdf"), eq("/older-name.pdf"),
            eq("/older-name.pdf"), eq("/older-name.pdf"))).thenReturn(true);

        assertFalse(attachments.isPubliclyServable(link));
    }

    private void failRecordLookup() {
        reset(jdbc);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class)))
            .thenThrow(new DataAccessResourceFailureException("unavailable"));
    }

    @Test
    void aLinkToAPrivateFileIsNotServable() throws IOException {
        Path target = file("private/notices/guide.png");
        Path link = Files.createDirectories(uploads.resolve("notice_content")).resolve("guide.png");
        Files.createSymbolicLink(link, target);

        assertFalse(attachments.isPubliclyServable(link));
    }

    @Test
    void filesOutsideTheUploadRootAreNotServable() throws IOException {
        assertFalse(attachments.isPubliclyServable(uploads.getParent().resolve("elsewhere.png")));
        assertFalse(attachments.isPubliclyServable(uploads));
    }

    @Test
    void newAttachmentsAreStoredInThePrivateDirectory() {
        FileStorageService storage = new FileStorageService(new UploadStoragePaths(uploads.toString()));
        String url = storage.saveDocumentFile(UploadFixtures.pdfUpload("file", "guide.pdf"),
            AttachmentStorage.NOTICE_DIRECTORY, AttachmentStorage.NOTICE_PREFIX);

        assertTrue(url.startsWith("/uploads/private/notices/notice-attachment-"), url);
        assertTrue(Files.isRegularFile(uploads.resolve(url.substring("/uploads/".length()))));
        assertTrue(storage.deleteIfPresent(url));
        assertFalse(Files.exists(uploads.resolve(url.substring("/uploads/".length()))));
    }

    private Path file(String relative) throws IOException {
        Path file = uploads.resolve(relative);
        Files.createDirectories(file.getParent());
        return Files.write(file, new byte[] {1});
    }
}
