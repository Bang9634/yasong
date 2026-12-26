package com.bang9634.yasongmuseum.collection.controller;

import com.bang9634.yasongmuseum.common.validation.Pagination;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import com.bang9634.yasongmuseum.collection.dto.CollectionResponse;
import com.bang9634.yasongmuseum.collection.service.CollectionService;
import com.bang9634.yasongmuseum.common.dto.PagedResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/collections")
@RequiredArgsConstructor
public class CollectionController {

    private static final long MIN_RANDOM_COUNT = 1;
    private static final long MAX_RANDOM_COUNT = 20;

    private final CollectionService collectionService;

    /**
     * Get collections with pagination (Public API)
     */
    @GetMapping
    public ResponseEntity<PagedResponse<CollectionResponse>> getCollections(
            @RequestParam(defaultValue = "1")
            @Min(value = Pagination.MIN_PAGE, message = Pagination.PAGE_MESSAGE)
            @Max(value = Pagination.MAX_PAGE, message = Pagination.MAX_PAGE_MESSAGE) int page,
            @RequestParam(defaultValue = "10")
            @Min(value = Pagination.MIN_LIMIT, message = Pagination.MIN_LIMIT_MESSAGE)
            @Max(value = Pagination.MAX_LIMIT, message = Pagination.MAX_LIMIT_MESSAGE) int limit,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String yearFrom,
            @RequestParam(required = false) String yearTo
    ) {
        PagedResponse<CollectionResponse> response = collectionService.getCollections(page, limit, search, yearFrom, yearTo);
        return ResponseEntity.ok(response);
    }

    /**
     * Get random collections (Public API)
     * For "Other Works" recommendation section
     * 
     * @param count Number of random collections (default: 5, range: 1-20)
     * @param exclude Optional collection ID to exclude (e.g., currently viewing)
     */
    @GetMapping("/random")
    public ResponseEntity<List<CollectionResponse>> getRandomCollections(
            @RequestParam(defaultValue = "5")
            @Min(value = MIN_RANDOM_COUNT, message = "count는 {value} 이상이어야 합니다.")
            @Max(value = MAX_RANDOM_COUNT, message = "count는 {value} 이하여야 합니다.") int count,
            @RequestParam(required = false) Long exclude
    ) {
        List<CollectionResponse> collections = collectionService.getRandomCollections(count, exclude);
        return ResponseEntity.ok(collections);
    }

    /**
     * Get collection by ID (Public API)
     */
    @GetMapping("/{id}")
    public ResponseEntity<CollectionResponse> getCollectionById(@PathVariable Long id) {
        CollectionResponse collection = collectionService.getCollectionById(id);
        return ResponseEntity.ok(collection);
    }
}
