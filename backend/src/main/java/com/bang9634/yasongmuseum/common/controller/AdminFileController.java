package com.bang9634.yasongmuseum.common.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.bang9634.yasongmuseum.common.dto.OrphanFileReport;
import com.bang9634.yasongmuseum.common.service.OrphanFileReportService;

import lombok.RequiredArgsConstructor;

/**
 * Upload maintenance for administrators (ADMIN role via /api/admin/**).
 * The orphan check only reports; it never deletes files.
 */
@RestController
@RequestMapping("/api/admin/files")
@RequiredArgsConstructor
public class AdminFileController {

    private final OrphanFileReportService orphanFileReportService;

    /** GET /api/admin/files/orphans?graceDays=7 */
    @GetMapping("/orphans")
    public ResponseEntity<OrphanFileReport> reportOrphans(
            @RequestParam(defaultValue = "7") int graceDays) {
        return ResponseEntity.ok(orphanFileReportService.report(graceDays));
    }
}
