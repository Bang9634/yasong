package com.bang9634.yasongmuseum.common.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Where notice and contest attachments are stored, and which stored files the public
 * {@code /uploads/} resource handler must not serve.
 *
 * <p>Attachments are delivered only through the download API, which applies the parent content's
 * read rule. New attachments are stored under {@link #PRIVATE_DIRECTORY}, which the public handler
 * never serves. Attachments stored before that directory existed stay where they are (for example
 * {@code notices/notice-attachment-<uuid>.pdf}); they are recognised by their file name prefix and,
 * for files under those former attachment directories, by the file name recorded in the attachment tables.
 *
 * <p>Storage references keep the {@code /uploads/} form so that deletion, reference checks and the
 * orphan report treat both locations the same way.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AttachmentStorage {

    /** Upload-root subdirectory that the public {@code /uploads/} handler never serves. */
    public static final String PRIVATE_DIRECTORY = "private";
    public static final String NOTICE_DIRECTORY = PRIVATE_DIRECTORY + "/notices";
    public static final String CONTEST_DIRECTORY = PRIVATE_DIRECTORY + "/contests";
    public static final String NOTICE_PREFIX = "notice-attachment-";
    public static final String CONTEST_PREFIX = "contest-attachment-";

    /**
     * Top-level directories that held attachments before {@link #PRIVATE_DIRECTORY} existed. They also
     * hold contest images, so their files are additionally checked against the attachment records.
     */
    private static final Set<String> LEGACY_ATTACHMENT_DIRECTORIES = Set.of("notices", "contests");

    /**
     * Matches stored attachment references by their last path segment. Stored names are unique, so
     * this also covers references recorded with a different directory or URL prefix.
     */
    private static final String RECORDED_ATTACHMENT_QUERY =
        "SELECT EXISTS (SELECT 1 FROM notice_attachments WHERE RIGHT(file_url, CHAR_LENGTH(?)) = ?)"
            + " OR EXISTS (SELECT 1 FROM contest_attachments WHERE RIGHT(file_url, CHAR_LENGTH(?)) = ?)";

    private final UploadStoragePaths storagePaths;
    private final JdbcTemplate jdbc;

    /**
     * Returns true when the public {@code /uploads/} handler may serve the file. Attachment files,
     * anything under {@link #PRIVATE_DIRECTORY}, and files under {@code notices/} or {@code contests/}
     * whose record lookup fails are not servable.
     */
    public boolean isPubliclyServable(Path file) {
        Path root = storagePaths.getRoot();
        Path logical = file.toAbsolutePath().normalize();
        if (!logical.startsWith(root) || logical.equals(root)) {
            return false;
        }

        Set<String> names = new LinkedHashSet<>();
        names.add(logical.getFileName().toString());
        Path logicalRelative = root.relativize(logical);
        if (isUnderPrivateDirectory(logicalRelative)) {
            return false;
        }
        boolean legacyLocation = isUnderLegacyAttachmentDirectory(logicalRelative);

        // Also judge the target of any symbolic link, so a link cannot expose a private file.
        try {
            Path realRoot = root.toRealPath();
            Path real = logical.toRealPath();
            if (real.startsWith(realRoot) && !real.equals(realRoot)) {
                Path realRelative = realRoot.relativize(real);
                if (isUnderPrivateDirectory(realRelative)) {
                    return false;
                }
                legacyLocation |= isUnderLegacyAttachmentDirectory(realRelative);
            }
            names.add(real.getFileName().toString());
        } catch (IOException e) {
            log.debug("Could not resolve upload file {}", logical, e);
            return false;
        }

        for (String name : names) {
            if (hasAttachmentPrefix(name)) {
                return false;
            }
        }
        // Attachments were only ever stored directly under notices/ and contests/ (now private/), so
        // the record lookup is limited to those directories: other images need no query per request
        // and stay available while the database is unreachable.
        if (legacyLocation) {
            for (String name : names) {
                if (isRecordedAttachment(name)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isUnderPrivateDirectory(Path relative) {
        return isUnderTopLevelDirectory(relative, Set.of(PRIVATE_DIRECTORY));
    }

    private static boolean isUnderLegacyAttachmentDirectory(Path relative) {
        return isUnderTopLevelDirectory(relative, LEGACY_ATTACHMENT_DIRECTORIES);
    }

    private static boolean isUnderTopLevelDirectory(Path relative, Set<String> directories) {
        return relative.getNameCount() > 1
            && directories.contains(relative.getName(0).toString().toLowerCase(Locale.ROOT));
    }

    private static boolean hasAttachmentPrefix(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith(NOTICE_PREFIX) || lower.startsWith(CONTEST_PREFIX);
    }

    private boolean isRecordedAttachment(String name) {
        String suffix = "/" + name;
        try {
            return !Boolean.FALSE.equals(
                jdbc.queryForObject(RECORDED_ATTACHMENT_QUERY, Boolean.class, suffix, suffix, suffix, suffix));
        } catch (DataAccessException e) {
            // Without the check the file might be an attachment, so it is not served.
            log.warn("Could not check whether {} is an attachment; not serving it", name, e);
            return true;
        }
    }
}
