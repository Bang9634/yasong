package com.bang9634.yasongmuseum.common.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Answers whether committed data still refers to an uploaded file.
 *
 * <p>Uploads normally get unique names, but a URL can also be copied into another record or into
 * rich-text content. A file is only deleted when no column that can hold an upload URL refers to it.
 */
@Component
public class UploadReferenceChecker {

    /** Columns that store an upload URL as their whole value. */
    private static final List<String> EXACT_COLUMNS = List.of(
        "exhibitions.image_url",
        "collections.image_url",
        "photos.image_url",
        "contests.image_url",
        "souvenirs.image_url",
        "notice_attachments.file_url",
        "contest_attachments.file_url");

    /**
     * Columns that may embed an upload URL inside HTML, JSON or prose. Site settings hold both
     * single image URLs and JSON such as the biography sections, so they are matched by substring.
     */
    private static final List<String> TEXT_COLUMNS = List.of(
        "website_settings.setting_value",
        "notices.content",
        "legal_terms.content",
        "update_logs.content",
        "exhibitions.description",
        "collections.description",
        "photos.description",
        "contests.description",
        "souvenirs.description");

    private static final String QUERY = buildQuery();

    private final JdbcTemplate jdbc;
    private final TransactionTemplate separateReadOnly;

    public UploadReferenceChecker(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.separateReadOnly = new TransactionTemplate(transactionManager);
        this.separateReadOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.separateReadOnly.setReadOnly(true);
    }

    /** Returns true when any committed record still refers to the given upload URL, using its own read-only transaction. */
    public boolean isReferenced(String url) {
        return Boolean.TRUE.equals(separateReadOnly.execute(status -> isReferencedInCurrentTransaction(url)));
    }

    /**
     * Same check on the caller's connection and transaction, so a caller that already runs in its own
     * transaction does not hold a second pooled connection while waiting for a third.
     */
    public boolean isReferencedInCurrentTransaction(String url) {
        Object[] arguments = new Object[EXACT_COLUMNS.size() + TEXT_COLUMNS.size()];
        Arrays.fill(arguments, url);
        return Boolean.TRUE.equals(jdbc.queryForObject(QUERY, Boolean.class, arguments));
    }

    private static String buildQuery() {
        var checks = new ArrayList<String>();
        for (String column : EXACT_COLUMNS) {
            String[] parts = column.split("\\.");
            checks.add("EXISTS (SELECT 1 FROM " + parts[0] + " WHERE " + parts[1] + " = ?)");
        }
        for (String column : TEXT_COLUMNS) {
            String[] parts = column.split("\\.");
            checks.add("EXISTS (SELECT 1 FROM " + parts[0] + " WHERE INSTR(" + parts[1] + ", ?) > 0)");
        }
        return "SELECT " + String.join(" OR ", checks);
    }
}
