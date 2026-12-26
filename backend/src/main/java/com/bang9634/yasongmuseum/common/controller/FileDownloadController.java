package com.bang9634.yasongmuseum.common.controller;

import com.bang9634.yasongmuseum.contest.entity.ContestAttachment;
import com.bang9634.yasongmuseum.contest.repository.ContestAttachmentRepository;
import com.bang9634.yasongmuseum.contest.repository.ContestRepository;
import com.bang9634.yasongmuseum.notice.entity.NoticeAttachment;
import com.bang9634.yasongmuseum.notice.exception.NoticeNotFoundException;
import com.bang9634.yasongmuseum.notice.repository.NoticeAttachmentRepository;
import com.bang9634.yasongmuseum.notice.repository.NoticeRepository;
import com.bang9634.yasongmuseum.user.entity.UserRole;
import com.bang9634.yasongmuseum.common.service.UploadStoragePaths;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.net.URLEncoder;
import java.util.Set;

/**
 * File Download Controller
 * Handles file downloads with proper Content-Disposition headers.
 *
 * An attachment is served only when its parent content can be read through the
 * same rule as the parent's detail endpoint. Otherwise the response is identical
 * to the one for an attachment that does not exist.
 */
@Slf4j
@RestController
@RequestMapping("/api/files")
@RequiredArgsConstructor
public class FileDownloadController {

    static final String ATTACHMENT_NOT_FOUND = "첨부파일을 찾을 수 없습니다.";

    /** Roles allowed to use the management notice endpoints (see SecurityConfig). */
    private static final Set<String> CONTENT_MANAGER_AUTHORITIES = Set.of(
            UserRole.ADMIN.getAuthority(), UserRole.MANAGER.getAuthority());

    private final NoticeAttachmentRepository noticeAttachmentRepository;
    private final ContestAttachmentRepository contestAttachmentRepository;
    private final NoticeRepository noticeRepository;
    private final ContestRepository contestRepository;
    private final UploadStoragePaths storagePaths;

    /**
     * Download notice attachment with original filename
     * GET /api/files/attachments/{attachmentId}
     *
     * Public requests follow GET /api/notices/{id} (published and not deleted).
     * Content managers follow GET /api/management/notices/{id} (not deleted).
     */
    @GetMapping("/attachments/{attachmentId}")
    public ResponseEntity<Resource> downloadAttachment(@PathVariable Long attachmentId,
                                                       Authentication authentication) {
        log.info("Downloading attachment ID: {}", attachmentId);

        NoticeAttachment attachment = noticeAttachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new NoticeNotFoundException(ATTACHMENT_NOT_FOUND));

        Long noticeId = attachment.getNotice() == null ? null : attachment.getNotice().getId();
        boolean readable = noticeId != null && (canManageContent(authentication)
                ? noticeRepository.findNoticeById(noticeId).isPresent()
                : noticeRepository.findVisibleNoticeById(noticeId).isPresent());
        if (!readable) {
            throw new NoticeNotFoundException(ATTACHMENT_NOT_FOUND);
        }

        return serve(attachment.getFileUrl(), attachment.getFileName());
    }

    /**
     * Download contest attachment with original filename
     * GET /api/files/contest-attachments/{attachmentId}
     *
     * Follows GET /api/contests/{id}: a contest is readable while it exists.
     */
    @GetMapping("/contest-attachments/{attachmentId}")
    public ResponseEntity<Resource> downloadContestAttachment(@PathVariable Long attachmentId) {
        log.info("Downloading contest attachment ID: {}", attachmentId);

        ContestAttachment attachment = contestAttachmentRepository.findById(attachmentId)
                .orElseThrow(() -> new NoticeNotFoundException(ATTACHMENT_NOT_FOUND));

        Long contestId = attachment.getContest() == null ? null : attachment.getContest().getId();
        if (contestId == null || contestRepository.findById(contestId).isEmpty()) {
            throw new NoticeNotFoundException(ATTACHMENT_NOT_FOUND);
        }

        return serve(attachment.getFileUrl(), attachment.getFileName());
    }

    private static boolean canManageContent(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(CONTENT_MANAGER_AUTHORITIES::contains);
    }

    /**
     * The response type is derived from the stored file's extension, not from the type
     * recorded at upload time; unknown extensions fall back to application/octet-stream.
     * The length is the stored file's actual size, not the size recorded at upload time.
     */
    private ResponseEntity<Resource> serve(String fileUrl, String fileName) {
        try {
            // Load file as Resource
            Path filePath = storagePaths.resolveUrl(fileUrl);
            Resource resource = new UrlResource(filePath.toUri());

            if (!resource.exists() || !resource.isReadable()) {
                throw new NoticeNotFoundException("파일을 읽을 수 없습니다.");
            }

            // Encode filename for Content-Disposition (support Korean filenames)
            String encodedFilename = URLEncoder.encode(fileName, StandardCharsets.UTF_8)
                    .replaceAll("\\+", "%20");

            // Set Content-Disposition header with original filename
            String contentDisposition = String.format("attachment; filename=\"%s\"; filename*=UTF-8''%s",
                    encodedFilename, encodedFilename);

            log.info("File downloaded successfully: {} (original: {})", fileUrl, fileName);

            return ResponseEntity.ok()
                    .contentType(MediaTypeFactory.getMediaType(filePath.getFileName().toString())
                            .orElse(MediaType.APPLICATION_OCTET_STREAM))
                    .header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition)
                    .contentLength(Files.size(filePath))
                    .body(resource);

        } catch (MalformedURLException | IllegalArgumentException e) {
            log.error("Invalid file path: {}", fileUrl, e);
            throw new NoticeNotFoundException("파일 경로가 올바르지 않습니다.");
        } catch (IOException e) {
            log.error("Cannot read file size: {}", fileUrl, e);
            throw new NoticeNotFoundException("파일을 읽을 수 없습니다.");
        }
    }
}
