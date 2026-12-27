package com.bang9634.yasongmuseum.common.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * Inspects uploaded bytes so that stored files match the format their extension and served
 * Content-Type claim. Images are identified by their signature and their dimensions are read from
 * the header without decoding pixel data; documents are checked against the signature of their
 * format family without unpacking archives.
 */
public final class UploadContentInspector {

    /** Number of leading bytes needed to identify every supported format. */
    static final int HEADER_LENGTH = 32;

    private static final byte[] PNG_SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    private static final byte[] JPEG_SIGNATURE = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] GIF87_SIGNATURE = "GIF87a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] GIF89_SIGNATURE = "GIF89a".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] RIFF_SIGNATURE = "RIFF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] WEBP_FORM_TYPE = "WEBP".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PDF_SIGNATURE = "%PDF-".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ZIP_LOCAL_FILE_SIGNATURE = {'P', 'K', 0x03, 0x04};
    /** An archive with no entries consists only of the end-of-central-directory record. */
    private static final byte[] ZIP_EMPTY_ARCHIVE_SIGNATURE = {'P', 'K', 0x05, 0x06};
    private static final byte[] OLE_SIGNATURE = {
        (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
    };

    private static final int VP8_FRAME_HEADER_LENGTH = 10;
    private static final int VP8L_HEADER_LENGTH = 5;
    private static final int VP8X_CHUNK_LENGTH = 10;

    private static final Map<String, String> CONTENT_TYPES = Map.ofEntries(
        Map.entry("jpg", "image/jpeg"),
        Map.entry("jpeg", "image/jpeg"),
        Map.entry("png", "image/png"),
        Map.entry("gif", "image/gif"),
        Map.entry("webp", "image/webp"),
        Map.entry("pdf", "application/pdf"),
        Map.entry("doc", "application/msword"),
        Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        Map.entry("xls", "application/vnd.ms-excel"),
        Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        Map.entry("ppt", "application/vnd.ms-powerpoint"),
        Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
        Map.entry("hwp", "application/x-hwp"),
        Map.entry("hwpx", "application/x-hwpx"),
        Map.entry("txt", "text/plain"),
        Map.entry("zip", "application/zip")
    );

    private UploadContentInspector() {
    }

    /** Image formats accepted for upload, with the extensions that may name them. */
    public enum ImageFormat {
        JPEG("jpeg", "jpg", "jpeg"),
        PNG("png", "png"),
        GIF("gif", "gif"),
        WEBP(null, "webp");

        private final String imageIoName;
        private final String canonicalExtension;
        private final String[] extensions;

        ImageFormat(String imageIoName, String... extensions) {
            this.imageIoName = imageIoName;
            this.canonicalExtension = extensions[0];
            this.extensions = extensions;
        }

        /** Keeps the requested extension when it names this format, otherwise uses the canonical one. */
        public String storedExtension(String requestedExtension) {
            return Arrays.asList(extensions).contains(requestedExtension) ? requestedExtension : canonicalExtension;
        }
    }

    /** Width and height read from an image header. */
    public record ImageSize(int width, int height) {
        public long pixels() {
            return (long) width * height;
        }
    }

    /** Document format families recognised by their leading signature. */
    enum DocumentFamily {
        PDF, ZIP, OLE, TEXT
    }

    public static Optional<ImageFormat> detectImageFormat(byte[] header) {
        if (startsWith(header, PNG_SIGNATURE)) {
            return Optional.of(ImageFormat.PNG);
        }
        if (startsWith(header, JPEG_SIGNATURE)) {
            return Optional.of(ImageFormat.JPEG);
        }
        if (startsWith(header, GIF87_SIGNATURE) || startsWith(header, GIF89_SIGNATURE)) {
            return Optional.of(ImageFormat.GIF);
        }
        if (startsWith(header, RIFF_SIGNATURE) && regionEquals(header, 8, WEBP_FORM_TYPE)) {
            return Optional.of(ImageFormat.WEBP);
        }
        return Optional.empty();
    }

    /**
     * Reads image dimensions without decoding pixel data.
     *
     * @param header the leading {@link #HEADER_LENGTH} bytes of the file (or all of it if shorter)
     * @param in the whole file from its first byte
     * @param fileSize total size of the file in bytes
     * @throws IOException when the header is truncated or malformed
     */
    public static ImageSize readImageSize(byte[] header, InputStream in, ImageFormat format, long fileSize) throws IOException {
        if (format == ImageFormat.WEBP) {
            return readWebpSize(header, fileSize);
        }
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format.imageIoName);
        if (!readers.hasNext()) {
            throw new IOException("No image reader available for " + format);
        }
        ImageReader reader = readers.next();
        try (ImageInputStream stream = new MemoryCacheImageInputStream(in)) {
            reader.setInput(stream, true, true);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (format == ImageFormat.GIF && header.length >= 10) {
                // A GIF canvas (logical screen) can be larger than its first frame.
                width = Math.max(width, unsignedShortLe(header, 6));
                height = Math.max(height, unsignedShortLe(header, 8));
            }
            return new ImageSize(width, height);
        } finally {
            reader.dispose();
        }
    }

    /**
     * Reads WebP dimensions after checking that the RIFF container is consistent with the file:
     * the RIFF size must account for the whole file, and the first chunk must fit inside it and
     * carry data beyond its frame header (or, for VP8X, be followed by the image chunks).
     */
    static ImageSize readWebpSize(byte[] header, long fileSize) throws IOException {
        if (header.length < 30 || detectImageFormat(header).orElse(null) != ImageFormat.WEBP) {
            throw new IOException("Truncated WebP header");
        }
        long riffSize = unsignedInt32Le(header, 4);
        // RIFF size covers everything after the 8-byte RIFF header; tolerate an unaccounted pad byte.
        boolean sizeMatches = riffSize + 8 == fileSize || (riffSize % 2 == 1 && riffSize + 9 == fileSize);
        if (!sizeMatches) {
            throw new IOException("RIFF size does not match the file size");
        }
        long chunkSize = unsignedInt32Le(header, 16);
        // The first chunk payload starts at offset 20 and must end within the RIFF container.
        if (chunkSize <= 0 || 20 + chunkSize > riffSize + 8) {
            throw new IOException("First WebP chunk does not fit in the RIFF container");
        }
        String chunk = new String(header, 12, 4, StandardCharsets.US_ASCII);
        switch (chunk) {
            case "VP8 " -> {
                // Lossy bitstream: 3-byte frame tag, start code 9D 01 2A, then 14-bit dimensions.
                if (chunkSize <= VP8_FRAME_HEADER_LENGTH) {
                    throw new IOException("VP8 chunk has no frame data");
                }
                if ((header[23] & 0xFF) != 0x9D || (header[24] & 0xFF) != 0x01 || (header[25] & 0xFF) != 0x2A) {
                    throw new IOException("Invalid VP8 start code");
                }
                return new ImageSize(unsignedShortLe(header, 26) & 0x3FFF, unsignedShortLe(header, 28) & 0x3FFF);
            }
            case "VP8L" -> {
                // Lossless bitstream: signature 0x2F, then 14-bit width-1 and height-1.
                if (chunkSize <= VP8L_HEADER_LENGTH) {
                    throw new IOException("VP8L chunk has no image data");
                }
                if ((header[20] & 0xFF) != 0x2F) {
                    throw new IOException("Invalid VP8L signature");
                }
                int bits = (header[21] & 0xFF) | (header[22] & 0xFF) << 8 | (header[23] & 0xFF) << 16 | (header[24] & 0xFF) << 24;
                return new ImageSize((bits & 0x3FFF) + 1, ((bits >>> 14) & 0x3FFF) + 1);
            }
            case "VP8X" -> {
                // Extended format: flags and reserved bytes, then 24-bit canvas width-1 and height-1.
                // The image itself is in later chunks, so the container must extend past VP8X.
                if (chunkSize != VP8X_CHUNK_LENGTH || riffSize <= 4 + 8 + VP8X_CHUNK_LENGTH) {
                    throw new IOException("VP8X chunk is not followed by image data");
                }
                return new ImageSize(unsignedInt24Le(header, 24) + 1, unsignedInt24Le(header, 27) + 1);
            }
            default -> throw new IOException("Unknown WebP chunk");
        }
    }

    /** Returns the family whose signature a file with this (lower-case) document extension must carry. */
    static Optional<DocumentFamily> documentFamily(String extension) {
        return Optional.ofNullable(switch (extension) {
            case "pdf" -> DocumentFamily.PDF;
            case "docx", "xlsx", "pptx", "hwpx", "zip" -> DocumentFamily.ZIP;
            case "doc", "xls", "ppt", "hwp" -> DocumentFamily.OLE;
            case "txt" -> DocumentFamily.TEXT;
            default -> null;
        });
    }

    /** Checks the leading signature of a binary document family. */
    static boolean hasSignature(byte[] header, DocumentFamily family) {
        return switch (family) {
            case PDF -> startsWith(header, PDF_SIGNATURE);
            case ZIP -> startsWith(header, ZIP_LOCAL_FILE_SIGNATURE)
                || startsWith(header, ZIP_EMPTY_ARCHIVE_SIGNATURE);
            case OLE -> startsWith(header, OLE_SIGNATURE);
            case TEXT -> throw new IllegalArgumentException("Text is checked with isPlainText");
        };
    }

    /**
     * Accepts text in any ASCII-compatible encoding (UTF-8, CP949, ...): NUL and other control
     * characters besides tab, line feed, form feed and carriage return mark the content as binary.
     */
    static boolean isPlainText(InputStream in) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) != -1) {
            for (int i = 0; i < read; i++) {
                int b = buffer[i] & 0xFF;
                if (b < 0x20 && b != '\t' && b != '\n' && b != '\f' && b != '\r') {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Content-Type for a stored upload, derived from the extension the server chose after validation
     * rather than from the client's declaration.
     */
    public static String contentTypeOf(String storedFileUrl) {
        if (storedFileUrl == null) {
            return "application/octet-stream";
        }
        String name = storedFileUrl.substring(storedFileUrl.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return CONTENT_TYPES.getOrDefault(extension, "application/octet-stream");
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        return regionEquals(data, 0, prefix);
    }

    private static boolean regionEquals(byte[] data, int offset, byte[] expected) {
        if (data.length < offset + expected.length) {
            return false;
        }
        return Arrays.equals(data, offset, offset + expected.length, expected, 0, expected.length);
    }

    private static int unsignedShortLe(byte[] data, int offset) {
        return (data[offset] & 0xFF) | (data[offset + 1] & 0xFF) << 8;
    }

    private static long unsignedInt32Le(byte[] data, int offset) {
        return (data[offset] & 0xFFL) | (data[offset + 1] & 0xFFL) << 8
            | (data[offset + 2] & 0xFFL) << 16 | (data[offset + 3] & 0xFFL) << 24;
    }

    private static int unsignedInt24Le(byte[] data, int offset) {
        return (data[offset] & 0xFF) | (data[offset + 1] & 0xFF) << 8 | (data[offset + 2] & 0xFF) << 16;
    }
}
