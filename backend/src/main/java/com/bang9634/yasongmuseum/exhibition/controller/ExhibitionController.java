package com.bang9634.yasongmuseum.exhibition.controller;

import com.bang9634.yasongmuseum.common.validation.Pagination;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import com.bang9634.yasongmuseum.common.dto.PagedResponse;
import com.bang9634.yasongmuseum.exhibition.dto.ExhibitionResponse;
import com.bang9634.yasongmuseum.exhibition.service.ExhibitionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/exhibitions")
@RequiredArgsConstructor
public class ExhibitionController {

    private final ExhibitionService exhibitionService;

    /**
     * Get exhibitions with pagination (Public API)
     * 
     * @param page Page number (1-based)
     * @param limit Items per page
     * @param search Search keyword (title, description)
     * @param status Exhibition status filter (ongoing, upcoming, past)
     * @param type Exhibition type filter (MEMORIAL, RETROSPECTIVE, GENERAL)
     */
    @GetMapping
    public ResponseEntity<PagedResponse<ExhibitionResponse>> getExhibitions(
            @RequestParam(defaultValue = "1")
            @Min(value = Pagination.MIN_PAGE, message = Pagination.PAGE_MESSAGE)
            @Max(value = Pagination.MAX_PAGE, message = Pagination.MAX_PAGE_MESSAGE) int page,
            @RequestParam(defaultValue = "10")
            @Min(value = Pagination.MIN_LIMIT, message = Pagination.MIN_LIMIT_MESSAGE)
            @Max(value = Pagination.MAX_LIMIT, message = Pagination.MAX_LIMIT_MESSAGE) int limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String status,  // ongoing, upcoming, past
            @RequestParam(required = false) String type     // MEMORIAL, RETROSPECTIVE, GENERAL
    ) {
        PagedResponse<ExhibitionResponse> response = exhibitionService.getExhibitions(page, limit, search, type, status);
        return ResponseEntity.ok(response);
    }

    /**
     * Get exhibition by ID (Public API)
     */
    @GetMapping("/{id}")
    public ResponseEntity<ExhibitionResponse> getExhibitionById(@PathVariable Long id) {
        ExhibitionResponse exhibition = exhibitionService.getExhibitionById(id);
        return ResponseEntity.ok(exhibition);
    }
}
