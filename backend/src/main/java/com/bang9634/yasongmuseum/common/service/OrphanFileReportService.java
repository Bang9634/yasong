package com.bang9634.yasongmuseum.common.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.bang9634.yasongmuseum.common.dto.OrphanFileReport;
import com.bang9634.yasongmuseum.common.dto.OrphanFileReport.OrphanFile;
import com.bang9634.yasongmuseum.common.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Lists uploaded files that no data refers to. This is a dry run: nothing is deleted.
 *
 * <p>A file is reported only when it is older than the grace period (so uploads whose record is
 * still being saved, or editor images not yet in a saved notice, are left out), is not already
 * queued for deletion, and is not referenced by any stored URL or rich-text column.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OrphanFileReportService {

    static final int MIN_GRACE_DAYS = 1;
    static final int MAX_GRACE_DAYS = 3650;
    static final int MAX_LISTED_FILES = 500;

    private final UploadStoragePaths storagePaths;
    private final UploadReferenceChecker references;
    private final JdbcTemplate jdbc;

    public OrphanFileReport report(int graceDays) {
        if (graceDays < MIN_GRACE_DAYS || graceDays > MAX_GRACE_DAYS) {
            throw new BusinessException("유예 기간은 " + MIN_GRACE_DAYS + "일 이상 " + MAX_GRACE_DAYS + "일 이하여야 합니다.");
        }
        Instant cutoff = Instant.now().minus(Duration.ofDays(graceDays));
        Set<String> queued = new HashSet<>(
            jdbc.queryForList("SELECT file_url FROM pending_file_deletions", String.class));

        int scanned = 0;
        int recent = 0;
        int referenced = 0;
        int queuedFiles = 0;
        long orphanBytes = 0;
        List<OrphanFile> orphans = new ArrayList<>();

        for (Path file : uploadedFiles()) {
            BasicFileAttributes attributes = attributes(file);
            if (attributes == null) {
                continue; // removed by a concurrent cleanup after the directory was listed
            }
            scanned++;
            Instant modified = attributes.lastModifiedTime().toInstant();
            if (modified.isAfter(cutoff)) {
                recent++;
                continue;
            }
            String url = toUrl(file);
            if (queued.contains(url)) {
                queuedFiles++;
                continue;
            }
            if (references.isReferenced(url)) {
                referenced++;
                continue;
            }
            long size = attributes.size();
            orphanBytes += size;
            orphans.add(new OrphanFile(url, size, modified));
        }

        orphans.sort(Comparator.comparing(OrphanFile::url));
        boolean truncated = orphans.size() > MAX_LISTED_FILES;
        log.info("Orphan file report: scanned={}, orphans={}, graceDays={}", scanned, orphans.size(), graceDays);
        return new OrphanFileReport(graceDays, cutoff, scanned, recent, referenced, queuedFiles,
            orphans.size(), orphanBytes, truncated,
            truncated ? List.copyOf(orphans.subList(0, MAX_LISTED_FILES)) : List.copyOf(orphans));
    }

    /** Regular files under the upload root; symbolic links are neither followed nor reported. */
    private List<Path> uploadedFiles() {
        Path root = storagePaths.getRoot();
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (var paths = Files.walk(root)) {
            return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private String toUrl(Path file) {
        Path relative = storagePaths.getRoot().relativize(file);
        return UploadStoragePaths.URL_PREFIX + StreamSupport.stream(relative.spliterator(), false)
            .map(Path::toString)
            .collect(Collectors.joining("/"));
    }

    /** Returns null when the file has disappeared since the directory was listed. */
    private static BasicFileAttributes attributes(Path file) {
        try {
            return Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
