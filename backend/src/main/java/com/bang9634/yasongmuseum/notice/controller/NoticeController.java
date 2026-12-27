package com.bang9634.yasongmuseum.notice.controller;

import com.bang9634.yasongmuseum.common.validation.Pagination;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.bang9634.yasongmuseum.common.dto.PagedResponse;
import com.bang9634.yasongmuseum.notice.dto.NoticeNavigationResponse;
import com.bang9634.yasongmuseum.notice.dto.NoticeResponse;
import com.bang9634.yasongmuseum.notice.service.NoticeService;

import lombok.RequiredArgsConstructor;

/**
 * Notice Controller
 * Public endpoints for fetching notices.
 */
@RestController
@RequestMapping("/api/notices")
@RequiredArgsConstructor
public class NoticeController {

    private final NoticeService noticeService;
    
    /**
     * Get notices with pagination (Public API)
     * Always returns only PUBLISHED notices for security
     * 
     * @param page Page number (1-based)
     * @param limit Items per page
     * @param search Search keyword (title, content)
     * @param category Notice category filter (NOTICE, EVENT, GUIDE, CONTEST)
     */
    @GetMapping
    public ResponseEntity<PagedResponse<NoticeResponse>> getNotices(
            @RequestParam(defaultValue = "1")
            @Min(value = Pagination.MIN_PAGE, message = Pagination.PAGE_MESSAGE)
            @Max(value = Pagination.MAX_PAGE, message = Pagination.MAX_PAGE_MESSAGE) int page,
            @RequestParam(defaultValue = "10")
            @Min(value = Pagination.MIN_LIMIT, message = Pagination.MIN_LIMIT_MESSAGE)
            @Max(value = Pagination.MAX_LIMIT, message = Pagination.MAX_LIMIT_MESSAGE) int limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String category
    ) {
        // Force PUBLISHED status for public API (security)
        PagedResponse<NoticeResponse> response = noticeService.getNotices(page, limit, search, category, "PUBLISHED");
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{id}")
    public ResponseEntity<NoticeResponse> getVisibleNotice(@PathVariable Long id) {
        NoticeResponse notice = noticeService.getVisibleNoticeById(id);
        return ResponseEntity.ok(notice);
    }

    /**
     * Previous and next visible notices for the detail page, in public list order.
     * Returns 404 for notices that the detail endpoint would not show.
     */
    @GetMapping("/{id}/navigation")
    public ResponseEntity<NoticeNavigationResponse> getVisibleNoticeNavigation(@PathVariable Long id) {
        return ResponseEntity.ok(noticeService.getVisibleNoticeNavigation(id));
    }
}
