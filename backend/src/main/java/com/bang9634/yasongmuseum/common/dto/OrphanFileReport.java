package com.bang9634.yasongmuseum.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * Dry-run result of the orphan file check. Counts cover every scanned file;
 * {@code files} lists at most a fixed number of orphans and {@code truncated} says when more exist.
 */
public record OrphanFileReport(
        int graceDays,
        Instant modifiedBefore,
        int scannedFiles,
        int recentFiles,
        int referencedFiles,
        int queuedFiles,
        int orphanFiles,
        long orphanBytes,
        boolean truncated,
        List<OrphanFile> files) {

    public record OrphanFile(String url, long size, Instant lastModified) {
    }
}
