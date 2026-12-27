package com.bang9634.yasongmuseum.notice.dto;

/**
 * Neighbours of a notice in the public notice list order.
 *
 * <p>{@code next} is the notice listed directly above the current one (newer, or pinned
 * ahead of it) and {@code previous} is the notice listed directly below it. Either side is
 * {@code null} when the current notice is the first or last visible entry.
 */
public record NoticeNavigationResponse(NoticeNavigationItem previous, NoticeNavigationItem next) {
}
