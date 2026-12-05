package com.bang9634.yasongmuseum.common.service;

import com.bang9634.yasongmuseum.website.exception.FileUploadException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * File Storage Service
 * Handles file upload, deletion, and validation.
 * Provides reusable file storage functionality for the entire application.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class FileStorageService {

    private final UploadStoragePaths storagePaths;

    @Value("${file.upload.max-size:10485760}") // 10MB default
    private long maxFileSize = 10485760;

    private static final List<String> ALLOWED_IMAGE_EXTENSIONS = Arrays.asList("jpg", "jpeg", "png", "gif", "webp");
    private static final List<String> ALLOWED_DOCUMENT_EXTENSIONS = Arrays.asList("pdf", "hwp", "hwpx", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "zip");

    /**
     * Save uploaded file to the specified subdirectory
     * 
     * @param file MultipartFile to save
     * @param subDir Subdirectory (e.g., "hero", "artworks", "exhibitions")
     * @param prefix Filename prefix (e.g., "hero-", "artwork-")
     * @return Saved file's relative URL path (e.g., "/uploads/hero/hero-uuid.jpg")
     */
    public String saveFile(MultipartFile file, String subDir, String prefix) {
        validateFile(file);
        return saveFileInternal(file, subDir, prefix);
    }

    /**
     * Save uploaded file to the specified subdirectory (for documents)
     * Use this when you've already validated with validateDocumentFile()
     * 
     * @param file MultipartFile to save
     * @param subDir Subdirectory (e.g., "notices")
     * @param prefix Filename prefix (e.g., "notice-attachment-")
     * @return Saved file's relative URL path
     */
    public String saveDocumentFile(MultipartFile file, String subDir, String prefix) {
        validateDocumentFile(file);
        return saveFileInternal(file, subDir, prefix);
    }

    /**
     * Internal method to save file without validation
     */
    private String saveFileInternal(MultipartFile file, String subDir, String prefix) {
        try {
            String savedFileName = generateFileName(file.getOriginalFilename(), prefix);
            Path uploadPath = storagePaths.resolveRelative(subDir);
            
            if (!Files.exists(uploadPath)) {
                Files.createDirectories(uploadPath);
            }

            Path filePath = storagePaths.resolveRelative(subDir + "/" + savedFileName);
            try (var input = file.getInputStream()) {
                Files.copy(input, filePath, StandardCopyOption.REPLACE_EXISTING);
            }

            String fileUrl = UploadStoragePaths.URL_PREFIX + subDir + "/" + savedFileName;
            log.info("File saved successfully: {}", fileUrl);
            
            return fileUrl;

        } catch (IOException e) {
            log.error("Failed to save file", e);
            throw new FileUploadException("파일 저장 중 오류가 발생했습니다.", e);
        }
    }

    /**
     * Delete file by URL path, logging but otherwise ignoring failures.
     * Prefer {@link TransactionalFileOperations} for changes tied to database records.
     *
     * @param fileUrl File URL (e.g., "/uploads/hero/hero-uuid.jpg")
     */
    public void deleteFile(String fileUrl) {
        deleteIfPresent(fileUrl);
    }

    /**
     * Delete file by URL path.
     *
     * @return false only when an existing upload could not be removed and the deletion may be retried;
     *         a missing file or a URL outside the upload directory counts as nothing left to delete
     */
    public boolean deleteIfPresent(String fileUrl) {
        if (fileUrl == null || fileUrl.isEmpty()) {
            return true;
        }

        Path filePath;
        try {
            filePath = storagePaths.resolveUrl(fileUrl);
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring deletion of a URL outside the upload directory: {}", fileUrl);
            return true;
        }

        try {
            if (Files.deleteIfExists(filePath)) {
                log.info("File deleted successfully: {}", fileUrl);
            }
            return true;
        } catch (IOException e) {
            log.warn("Failed to delete file: {}", fileUrl, e);
            return false;
        }
    }

    /**
     * Validate uploaded file (images only)
     * 
     * @param file MultipartFile to validate
     * @throws FileUploadException if validation fails
     */
    public void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new FileUploadException("파일이 비어있습니다.");
        }

        if (file.getSize() > maxFileSize) {
            throw new FileUploadException("파일 크기는 " + (maxFileSize / 1024 / 1024) + "MB를 초과할 수 없습니다.");
        }

        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || !hasAllowedExtension(originalFilename)) {
            throw new FileUploadException("허용되지 않는 파일 형식입니다. (jpg, jpeg, png, gif, webp만 가능)");
        }

        String contentType = file.getContentType();
        if (contentType != null && !contentType.startsWith("image/")) {
            throw new FileUploadException("이미지 파일만 업로드 가능합니다.");
        }
    }

    /**
     * Validate uploaded document file (supports images + documents)
     * 
     * @param file MultipartFile to validate
     * @throws FileUploadException if validation fails
     */boolean hasAllowedDocumentExtension(String filename) {
        String extension = filename.substring(filename.lastIndexOf(".") + 1).toLowerCase();
        return ALLOWED_IMAGE_EXTENSIONS.contains(extension) || ALLOWED_DOCUMENT_EXTENSIONS.contains(extension);
    }

    public void validateDocumentFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new FileUploadException("파일이 비어있습니다.");
        }

        if (file.getSize() > maxFileSize) {
            throw new FileUploadException("파일 크기는 " + (maxFileSize / 1024 / 1024) + "MB를 초과할 수 없습니다.");
        }

        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || !hasAllowedDocumentExtension(originalFilename)) {
            throw new FileUploadException("허용되지 않는 파일 형식입니다. (pdf, hwp, hwpx, doc, docx, xls, xlsx, ppt, pptx, txt, zip, jpg, jpeg, png, gif, webp만 가능)");
        }
    }

    private boolean hasAllowedExtension(String filename) {
        String extension = filename.substring(filename.lastIndexOf(".") + 1).toLowerCase();
        return ALLOWED_IMAGE_EXTENSIONS.contains(extension);
    }

    private String generateFileName(String originalFilename, String prefix) {
        String extension = originalFilename.substring(originalFilename.lastIndexOf("."));
        return prefix + UUID.randomUUID() + extension;
    }
}
