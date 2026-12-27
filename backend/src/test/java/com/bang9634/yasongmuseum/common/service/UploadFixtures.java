package com.bang9634.yasongmuseum.common.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.imageio.ImageIO;

import org.springframework.mock.web.MockMultipartFile;

/** Tiny in-memory upload contents for tests; nothing here is stored as a binary fixture. */
public final class UploadFixtures {

    private UploadFixtures() {
    }

    /** Encodes a small image with ImageIO ("png", "jpeg" or "gif"). */
    public static byte[] image(String format, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0x336699);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, format, out)) {
                throw new IllegalArgumentException("No writer for " + format);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    public static byte[] png() {
        return image("png", 4, 3);
    }

    /** A PNG consisting only of a valid IHDR declaring the given size (and IEND), without pixel data. */
    public static byte[] pngHeaderOnly(int width, int height) {
        ByteBuffer ihdr = ByteBuffer.allocate(13).putInt(width).putInt(height)
            .put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
        writePngChunk(out, "IHDR", ihdr.array());
        writePngChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    /** Small lossless WebP container (VP8L) for the given size, with placeholder bitstream bytes. */
    public static byte[] webpLossless(int width, int height) {
        return riffWebp(vp8lChunk(width, height));
    }

    /** Small lossy WebP container (VP8) for the given size, with placeholder frame bytes. */
    public static byte[] webpLossy(int width, int height) {
        byte[] payload = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .put(new byte[] {0, 0, 0, (byte) 0x9D, 0x01, 0x2A})
            .putShort((short) width).putShort((short) height)
            .put(new byte[] {1, 2, 3, 4, 5, 6}).array();
        return riffWebp(chunk("VP8 ", payload));
    }

    /** Small extended WebP container (VP8X) for the given canvas size, followed by an image chunk. */
    public static byte[] webpExtended(int width, int height) {
        int w = width - 1;
        int h = height - 1;
        byte[] payload = {
            0, 0, 0, 0,
            (byte) w, (byte) (w >>> 8), (byte) (w >>> 16),
            (byte) h, (byte) (h >>> 8), (byte) (h >>> 16)
        };
        return riffWebp(chunk("VP8X", payload), vp8lChunk(1, 1));
    }

    /** A WebP cut off after its 30-byte header; the RIFF size still declares the original length. */
    public static byte[] truncatedWebp() {
        return java.util.Arrays.copyOf(webpLossless(640, 480), 30);
    }

    public static byte[] pdf() {
        return "%PDF-1.4\n1 0 obj << >> endobj\ntrailer << >>\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    }

    /** A valid ZIP archive with no entries (only the end-of-central-directory record). */
    public static byte[] emptyZip() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.finish();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** A small real ZIP archive, structurally like an OOXML/HWPX container. */
    public static byte[] zip() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** The OLE compound document signature followed by padding, as in .doc/.xls/.ppt/.hwp files. */
    public static byte[] ole() {
        byte[] data = new byte[512];
        System.arraycopy(new byte[] {
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
        }, 0, data, 0, 8);
        return data;
    }

    public static MockMultipartFile pngUpload(String field, String name) {
        return new MockMultipartFile(field, name, "image/png", png());
    }

    public static MockMultipartFile webpUpload(String field, String name) {
        return new MockMultipartFile(field, name, "image/webp", webpLossless(4, 3));
    }

    public static MockMultipartFile pdfUpload(String field, String name) {
        return new MockMultipartFile(field, name, "application/pdf", pdf());
    }

    private static byte[] vp8lChunk(int width, int height) {
        int bits = (width - 1) | (height - 1) << 14;
        byte[] payload = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .put((byte) 0x2F).putInt(bits).put(new byte[] {1, 2, 3, 4, 5, 6, 7}).array();
        return chunk("VP8L", payload);
    }

    private static byte[] chunk(String fourCc, byte[] payload) {
        ByteBuffer buffer = ByteBuffer.allocate(8 + payload.length + payload.length % 2).order(ByteOrder.LITTLE_ENDIAN);
        return buffer.put(fourCc.getBytes(StandardCharsets.US_ASCII)).putInt(payload.length).put(payload).array();
    }

    private static byte[] riffWebp(byte[]... chunks) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes("WEBP".getBytes(StandardCharsets.US_ASCII));
        for (byte[] c : chunks) {
            body.writeBytes(c);
        }
        byte[] payload = body.toByteArray();
        return ByteBuffer.allocate(8 + payload.length).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(payload.length).put(payload).array();
    }

    private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        out.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
        out.writeBytes(typeBytes);
        out.writeBytes(data);
        out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }
}
