package com.bang9634.yasongmuseum.common.service;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import com.bang9634.yasongmuseum.website.exception.FileUploadException;

/** Verifies that uploaded file contents match the declared type before anything is written. */
class FileContentValidationTest {

    @TempDir
    Path root;

    private UploadStoragePaths paths;
    private FileStorageService storage;

    @BeforeEach
    void setUp() {
        paths = new UploadStoragePaths(root.toString());
        storage = new FileStorageService(paths);
    }

    // ==================== Images ====================

    @Test
    void acceptsGeneratedImagesOfEveryAllowedFormat() throws Exception {
        assertStoredImage("photo.png", "image/png", UploadFixtures.image("png", 5, 4), ".png");
        assertStoredImage("photo.jpg", "image/jpeg", UploadFixtures.image("jpeg", 5, 4), ".jpg");
        assertStoredImage("photo.JPEG", "image/jpeg", UploadFixtures.image("jpeg", 5, 4), ".jpeg");
        assertStoredImage("anim.gif", "image/gif", UploadFixtures.image("gif", 5, 4), ".gif");
        assertStoredImage("lossless.webp", "image/webp", UploadFixtures.webpLossless(640, 480), ".webp");
        assertStoredImage("lossy.webp", "image/webp", UploadFixtures.webpLossy(640, 480), ".webp");
        assertStoredImage("extended.webp", "image/webp", UploadFixtures.webpExtended(640, 480), ".webp");
    }

    @Test
    void rejectsTextNamedAsAnImageWithoutWritingAnything() throws Exception {
        var upload = new MockMultipartFile("image", "photo.jpg", "image/jpeg", "<html>not an image</html>".getBytes());
        assertThrows(FileUploadException.class, () -> storage.saveFile(upload, "photos", "photo-"));
        assertThrows(FileUploadException.class, () -> storage.saveDocumentFile(upload, "notices", "notice-"));
        assertNoFiles();
    }

    @Test
    void storesAnotherAllowedImageFormatUnderTheExtensionOfItsActualContent() throws Exception {
        // Policy: a mislabelled but genuine image is kept, renamed to its real format, so the
        // Content-Type derived from the stored name always matches the bytes.
        var upload = new MockMultipartFile("image", "photo.jpg", "image/jpeg", UploadFixtures.png());

        String url = storage.saveFile(upload, "photos", "photo-");

        assertTrue(url.endsWith(".png"), url);
        assertEquals("image/png", UploadContentInspector.contentTypeOf(url));
        assertTrue(storage.saveDocumentFile(upload, "notices", "notice-").endsWith(".png"));
    }

    @Test
    void rejectsImagesAboveThePixelLimitFromTheirHeaderAlone() throws Exception {
        // 100000 x 100000 would need tens of gigabytes to decode; only the header is read.
        var hugePng = new MockMultipartFile("image", "huge.png", "image/png", UploadFixtures.pngHeaderOnly(100_000, 100_000));
        var hugeWebp = new MockMultipartFile("image", "huge.webp", "image/webp", UploadFixtures.webpExtended(10_000, 10_000));

        var error = assertThrows(FileUploadException.class, () -> storage.saveFile(hugePng, "photos", "photo-"));
        assertTrue(error.getMessage().contains("해상도"), error.getMessage());
        assertThrows(FileUploadException.class, () -> storage.saveFile(hugeWebp, "photos", "photo-"));
        assertThrows(FileUploadException.class, () -> storage.saveDocumentFile(hugePng, "notices", "notice-"));
        assertNoFiles();
    }

    @Test
    void pixelLimitIsConfigurable() throws Exception {
        ReflectionTestUtils.setField(storage, "maxImagePixels", 100L);
        var upload = new MockMultipartFile("image", "photo.png", "image/png", UploadFixtures.image("png", 11, 10));
        assertThrows(FileUploadException.class, () -> storage.saveFile(upload, "photos", "photo-"));

        ReflectionTestUtils.setField(storage, "maxImagePixels", 110L);
        assertTrue(storage.saveFile(upload, "photos", "photo-").endsWith(".png"));
    }

    @Test
    void rejectsTruncatedOrMalformedImageHeaders() throws Exception {
        byte[] png = UploadFixtures.png();
        byte[] truncatedPng = java.util.Arrays.copyOf(png, 12);
        byte[] badWebp = UploadFixtures.webpLossless(4, 3);
        badWebp[20] = 0; // wrong VP8L signature byte

        for (var upload : List.of(
                new MockMultipartFile("image", "a.png", "image/png", truncatedPng),
                new MockMultipartFile("image", "a.webp", "image/webp", badWebp),
                new MockMultipartFile("image", "a.jpg", "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}),
                new MockMultipartFile("image", "a.gif", "image/gif", "GIF89a".getBytes()))) {
            assertThrows(FileUploadException.class, () -> storage.saveFile(upload, "photos", "photo-"), upload.getOriginalFilename());
        }
        assertNoFiles();
    }

    @Test
    void rejectsWebpWhoseContainerDoesNotHoldImageData() throws Exception {
        byte[] valid = UploadFixtures.webpLossless(640, 480);

        byte[] riffLongerThanFile = UploadFixtures.truncatedWebp();

        byte[] chunkPastContainer = java.util.Arrays.copyOf(valid, 30);
        setInt32Le(chunkPastContainer, 4, 22);
        setInt32Le(chunkPastContainer, 16, 12);

        byte[] headerWithoutData = java.util.Arrays.copyOf(valid, 30);
        setInt32Le(headerWithoutData, 4, 22);
        setInt32Le(headerWithoutData, 16, 5);

        byte[] emptyChunk = valid.clone();
        setInt32Le(emptyChunk, 16, 0);

        byte[] extendedOnly = java.util.Arrays.copyOf(UploadFixtures.webpExtended(640, 480), 30);
        setInt32Le(extendedOnly, 4, 22);

        byte[] trailingGarbage = java.util.Arrays.copyOf(valid, valid.length + 4);

        for (byte[] bytes : List.of(riffLongerThanFile, chunkPastContainer, headerWithoutData, emptyChunk, extendedOnly, trailingGarbage)) {
            var upload = new MockMultipartFile("image", "photo.webp", "image/webp", bytes);
            assertThrows(FileUploadException.class, () -> storage.saveFile(upload, "photos", "photo-"));
        }
        assertNoFiles();
    }

    @Test
    void acceptsWebpWithAnUnaccountedOddPaddingByte() throws Exception {
        // An 11-byte VP8L payload followed by its pad byte, with the RIFF size excluding the pad.
        byte[] bytes = UploadFixtures.webpLossless(4, 3);
        setInt32Le(bytes, 16, 11);
        setInt32Le(bytes, 4, bytes.length - 9);

        assertStoredImage("padded.webp", "image/webp", bytes, ".webp");
    }

    @Test
    void failedReplacementUploadLeavesExistingFilesUntouched() throws Exception {
        String existing = storage.saveFile(new MockMultipartFile("image", "old.png", "image/png", UploadFixtures.png()), "photos", "photo-");
        byte[] before = Files.readAllBytes(paths.resolveUrl(existing));

        var invalid = new MockMultipartFile("image", "new.png", "image/png", "plain text".getBytes());
        assertThrows(FileUploadException.class, () -> storage.saveFile(invalid, "photos", "photo-"));

        try (var files = Files.list(root.resolve("photos"))) {
            assertEquals(List.of(paths.resolveUrl(existing)), files.toList());
        }
        assertArrayEquals(before, Files.readAllBytes(paths.resolveUrl(existing)));
    }

    // ==================== Documents ====================

    @Test
    void acceptsDocumentsWhoseSignatureMatchesTheirExtension() throws Exception {
        assertStoredDocument("안내.pdf", UploadFixtures.pdf(), "application/pdf");
        assertStoredDocument("form.docx", UploadFixtures.zip(), "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertStoredDocument("table.xlsx", UploadFixtures.zip(), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertStoredDocument("slides.pptx", UploadFixtures.zip(), "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        assertStoredDocument("form.hwpx", UploadFixtures.zip(), "application/x-hwpx");
        assertStoredDocument("bundle.zip", UploadFixtures.zip(), "application/zip");
        assertStoredDocument("empty.zip", UploadFixtures.emptyZip(), "application/zip");
        assertStoredDocument("form.hwp", UploadFixtures.ole(), "application/x-hwp");
        assertStoredDocument("legacy.doc", UploadFixtures.ole(), "application/msword");
        assertStoredDocument("legacy.xls", UploadFixtures.ole(), "application/vnd.ms-excel");
        assertStoredDocument("legacy.ppt", UploadFixtures.ole(), "application/vnd.ms-powerpoint");
        assertStoredDocument("readme.txt", "공모전 안내\r\n\t제출 기한: 12월 31일\n".getBytes(StandardCharsets.UTF_8), "text/plain");
        assertStoredDocument("cp949.txt", "안내".getBytes("MS949"), "text/plain");
        assertStoredDocument("poster.webp", UploadFixtures.webpLossless(4, 3), "image/webp");
    }

    @ParameterizedTest
    @CsvSource({
        "guide.pdf, zip",
        "form.docx, pdf",
        "form.hwpx, ole",
        "bundle.zip, text",
        "form.hwp, zip",
        "legacy.doc, pdf",
        "legacy.xls, text",
        "slides.ppt, zip",
        "notes.txt, png",
        "notes.txt, nul",
        "poster.png, pdf"
    })
    void rejectsDocumentsWhoseContentDoesNotMatchTheirExtension(String name, String content) throws Exception {
        byte[] bytes = switch (content) {
            case "pdf" -> UploadFixtures.pdf();
            case "zip" -> UploadFixtures.zip();
            case "ole" -> UploadFixtures.ole();
            case "png" -> UploadFixtures.png();
            case "nul" -> "text\0with NUL".getBytes(StandardCharsets.US_ASCII);
            default -> "just some text".getBytes(StandardCharsets.US_ASCII);
        };
        var upload = new MockMultipartFile("file", name, "application/octet-stream", bytes);

        assertThrows(FileUploadException.class, () -> storage.saveDocumentFile(upload, "notices", "notice-"));
        assertNoFiles();
    }

    @Test
    void contentTypeComesFromTheStoredExtension() {
        assertEquals("image/jpeg", UploadContentInspector.contentTypeOf("/uploads/a/b.JPG"));
        assertEquals("application/pdf", UploadContentInspector.contentTypeOf("/uploads/notices/x.pdf"));
        assertEquals("application/octet-stream", UploadContentInspector.contentTypeOf("/uploads/notices/x.html"));
        assertEquals("application/octet-stream", UploadContentInspector.contentTypeOf("/uploads/notices/noextension"));
        assertEquals("application/octet-stream", UploadContentInspector.contentTypeOf(null));
    }

    private void assertStoredImage(String name, String declaredType, byte[] bytes, String expectedSuffix) throws Exception {
        String url = storage.saveFile(new MockMultipartFile("image", name, declaredType, bytes), "photos", "photo-");
        assertTrue(url.endsWith(expectedSuffix), url);
        assertArrayEquals(bytes, Files.readAllBytes(paths.resolveUrl(url)));
    }

    private void assertStoredDocument(String name, byte[] bytes, String expectedContentType) throws Exception {
        // The client declaration is deliberately wrong to show it does not decide the stored type.
        var upload = new MockMultipartFile("file", name, "text/html", bytes);
        String url = storage.saveDocumentFile(upload, "notices", "notice-");
        assertArrayEquals(bytes, Files.readAllBytes(paths.resolveUrl(url)));
        assertEquals(expectedContentType, UploadContentInspector.contentTypeOf(url), name);
    }

    private static void setInt32Le(byte[] data, int offset, int value) {
        java.nio.ByteBuffer.wrap(data, offset, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(value);
    }

    private void assertNoFiles() throws Exception {
        try (var files = Files.walk(root)) {
            assertEquals(List.of(), files.filter(Files::isRegularFile).toList());
        }
    }
}
