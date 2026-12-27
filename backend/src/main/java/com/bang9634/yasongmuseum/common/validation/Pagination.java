package com.bang9634.yasongmuseum.common.validation;

/**
 * Shared bounds and messages for list request parameters.
 *
 * <p>Controllers apply these values with Bean Validation constraints on
 * {@code page}, {@code limit} and similar request parameters so that
 * out-of-range values are rejected with a 400 response by
 * {@link com.bang9634.yasongmuseum.common.exception.GlobalExceptionHandler}.
 */
public final class Pagination {

    /** Smallest valid 1-based page number. */
    public static final long MIN_PAGE = 1;

    /**
     * Largest valid 1-based page number.
     * Keeps the row offset {@code (page - 1) * limit} within int range for
     * every allowed limit: 100,000 * 1,000 = 100,000,000 &lt; 2,147,483,647.
     */
    public static final long MAX_PAGE = 100_000;

    /** Smallest valid page size. */
    public static final long MIN_LIMIT = 1;

    /** Largest page size accepted by list endpoints. */
    public static final long MAX_LIMIT = 100;

    /**
     * Largest page size accepted by the public notice list.
     * The notice detail page currently loads up to 1000 notices to find
     * the previous and next entries.
     */
    public static final long MAX_NOTICE_LIMIT = 1000;

    public static final String PAGE_MESSAGE = "page는 {value} 이상이어야 합니다.";
    public static final String MAX_PAGE_MESSAGE = "page는 {value} 이하여야 합니다.";
    public static final String MIN_LIMIT_MESSAGE = "limit은 {value} 이상이어야 합니다.";
    public static final String MAX_LIMIT_MESSAGE = "limit은 {value} 이하여야 합니다.";

    private Pagination() {
    }
}
