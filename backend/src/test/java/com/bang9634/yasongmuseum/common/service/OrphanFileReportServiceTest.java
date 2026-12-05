package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

class OrphanFileReportServiceTest {
    @TempDir Path uploads;

    @Test
    void filesRemovedByACleanupDuringTheScanAreSkippedInsteadOfFailingTheReport() throws IOException {
        Path photos = Files.createDirectories(uploads.resolve("photos"));
        for (String name : List.of("a.webp", "b.webp", "c.webp")) {
            Path file = Files.write(photos.resolve(name), new byte[] {1});
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofDays(30))));
        }
        var references = mock(UploadReferenceChecker.class);
        // The first reference check simulates a concurrent cleanup removing every other file.
        when(references.isReferenced(anyString())).thenAnswer(invocation -> {
            String checked = invocation.getArgument(0);
            try (var files = Files.list(photos)) {
                for (Path file : files.toList()) {
                    if (!checked.endsWith("/" + file.getFileName())) Files.delete(file);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return false;
        });
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of());
        var service = new OrphanFileReportService(new UploadStoragePaths(uploads.toString()), references, jdbc);

        var report = assertDoesNotThrow(() -> service.report(7));

        assertEquals(1, report.scannedFiles());
        assertEquals(1, report.orphanFiles());
    }
}
