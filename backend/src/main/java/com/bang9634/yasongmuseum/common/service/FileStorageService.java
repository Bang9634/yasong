package com.bang9634.yasongmuseum.common.service;

import com.bang9634.yasongmuseum.website.exception.FileUploadException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.bang9634.yasongmuseum.common.service.UploadContentInspector.DocumentFamily;
import com.bang9634.yasongmuseum.common.service.UploadContentInspector.ImageFormat;
import com.bang9634.yasongmuseum.common.service.UploadContentInspector.ImageSize;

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

    /** Upper bound on width x height so that later decoding of an accepted image stays bounded. */
    @Value("${file.upload.max-image-pixels:50000000}") // 50 megapixels default
    private long maxImagePixels = 50_000_000L;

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
        String extension = inspectImageFile(file);
        return saveFileInternal(file, subDir, prefix, extension);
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
        String extension = inspectDocumentFile(file);
        return saveFileInternal(file, subDir, prefix, extension);
    }

    /**
     * Internal method to save an already validated file under the extension chosen by validation
     */
    private String saveFileInternal(MultipartFile file, String subDir, String prefix, String extension) {
        try {
            String savedFileName = prefix + UUID.randomUUID() + "." + extension;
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
     * Validate uploaded file (images only).
     * The content must be a JPEG, PNG, GIF or WebP image within the configured pixel limit.
     *
     * @param file MultipartFile to validate
     * @throws FileUploadException if validation fails
     */
    public void validateFile(MultipartFile file) {
        inspectImageFile(file);
    }

    /**
     * Validate uploaded document file (supports images + documents).
     * The content must carry the signature of the format family named by its extension.
     *
     * @param file MultipartFile to validate
     * @throws FileUploadException if validation fails
     */
    public void validateDocumentFile(MultipartFile file) {
        inspectDocumentFile(file);
    }

    /**
     * Validates an image upload and returns the extension to store it under.
     * An image whose content is a different allowed format than its extension (e.g. PNG bytes named
     * .jpg) is accepted and stored under the extension of its actual format, so the served
     * Content-Type always matches the bytes.
     */
    private String inspectImageFile(MultipartFile file) {
        requireWithinSizeLimit(file);

        String extension = extensionOf(file.getOriginalFilename());
        if (!ALLOWED_IMAGE_EXTENSIONS.contains(extension)) {
            throw new FileUploadException("허용되지 않는 파일 형식입니다. (jpg, jpeg, png, gif, webp만 가능)");
        }

        String contentType = file.getContentType();
        if (contentType != null && !contentType.startsWith("image/")) {
            throw new FileUploadException("이미지 파일만 업로드 가능합니다.");
        }

        return inspectImageContent(file, extension);
    }

    /** Validates a document upload and returns the extension to store it under. */
    private String inspectDocumentFile(MultipartFile file) {
        requireWithinSizeLimit(file);

        String extension = extensionOf(file.getOriginalFilename());
        if (ALLOWED_IMAGE_EXTENSIONS.contains(extension)) {
            return inspectImageContent(file, extension);
        }
        if (!ALLOWED_DOCUMENT_EXTENSIONS.contains(extension)) {
            throw new FileUploadException("허용되지 않는 파일 형식입니다. (pdf, hwp, hwpx, doc, docx, xls, xlsx, ppt, pptx, txt, zip, jpg, jpeg, png, gif, webp만 가능)");
        }

        DocumentFamily family = UploadContentInspector.documentFamily(extension)
                .orElseThrow(() -> new IllegalStateException("No signature rule for ." + extension));
        boolean matches;
        if (family == DocumentFamily.TEXT) {
            try (InputStream in = file.getInputStream()) {
                matches = UploadContentInspector.isPlainText(in);
            } catch (IOException e) {
                throw new FileUploadException("파일을 읽을 수 없습니다.", e);
            }
        } else {
            matches = UploadContentInspector.hasSignature(readHeader(file), family);
        }
        if (!matches) {
            throw new FileUploadException("파일 내용이 확장자(." + extension + ")와 일치하지 않습니다.");
        }
        return extension;
    }

    private String inspectImageContent(MultipartFile file, String extension) {
        byte[] header = readHeader(file);
        ImageFormat format = UploadContentInspector.detectImageFormat(header)
                .orElseThrow(() -> new FileUploadException("올바른 이미지 파일이 아닙니다. (jpg, jpeg, png, gif, webp만 가능)"));

        ImageSize size;
        try (InputStream in = file.getInputStream()) {
            size = UploadContentInspector.readImageSize(header, in, format, file.getSize());
        } catch (IOException | RuntimeException e) {
            // Image readers may signal malformed input with unchecked exceptions as well.
            log.debug("Could not read image dimensions of {}", file.getOriginalFilename(), e);
            throw new FileUploadException("이미지 파일이 손상되었거나 읽을 수 없습니다.", e);
        }

        if (size.width() <= 0 || size.height() <= 0) {
            throw new FileUploadException("이미지 크기를 확인할 수 없습니다.");
        }
        if (size.pixels() > maxImagePixels) {
            throw new FileUploadException(String.format(
                    "이미지 해상도가 너무 큽니다. (%d x %d, 최대 %,d 화소)", size.width(), size.height(), maxImagePixels));
        }

        String storedExtension = format.storedExtension(extension);
        if (!storedExtension.equals(extension)) {
            log.info("Image named .{} contains {} data; storing it as .{}", extension, format, storedExtension);
        }
        return storedExtension;
    }

    private void requireWithinSizeLimit(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new FileUploadException("파일이 비어있습니다.");
        }

        if (file.getSize() > maxFileSize) {
            throw new FileUploadException("파일 크기는 " + (maxFileSize / 1024 / 1024) + "MB를 초과할 수 없습니다.");
        }
    }

    private static byte[] readHeader(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(UploadContentInspector.HEADER_LENGTH);
        } catch (IOException e) {
            throw new FileUploadException("파일을 읽을 수 없습니다.", e);
        }
    }

    private static String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
