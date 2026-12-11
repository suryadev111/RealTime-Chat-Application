package com.surya.chat.service;

import com.surya.chat.protocol.ErrorCodes;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Validates uploaded files by magic bytes / structure, strips image metadata via ImageIO re-encoding,
 * generates 320px thumbnails, sanitizes original filenames, and enforces storage path confinement.
 */
public class FileValidationService {

    public static final long MAX_IMAGE_PIXELS = 40_000_000L; // 40 MP decompression bomb guard
    public static final int THUMB_MAX_DIM = 320;
    public static final int DOCX_MAX_ENTRIES = 2_000;
    public static final long DOCX_MAX_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> KNOWN_EXTENSIONS = Set.of("jpg", "jpeg", "png", "pdf", "docx", "txt");

    public record ValidatedResult(
            String mimeType,
            String formatName,
            Path finalFile,
            long finalSizeBytes,
            Path thumbFile
    ) {
    }

    public static String sanitizeOriginalName(String rawName) {
        if (rawName == null) {
            return "attachment";
        }
        String name = rawName.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c >= 0x20 && c != 0x7F && c != '\0') {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim();
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1).trim();
        }
        if (cleaned.isEmpty()) {
            return "attachment";
        }
        if (cleaned.length() > 120) {
            int dot = cleaned.lastIndexOf('.');
            if (dot > 0 && dot < cleaned.length() - 1) {
                String ext = cleaned.substring(dot);
                int maxBase = Math.max(1, 120 - ext.length());
                cleaned = cleaned.substring(0, Math.min(dot, maxBase)) + ext;
            } else {
                cleaned = cleaned.substring(0, 120);
            }
        }
        return cleaned;
    }

    public static String randomStoredName() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static Path resolveInsideStorage(Path storageRoot, String storedName) {
        if (storedName == null || storedName.isBlank() || storedName.contains("/")
                || storedName.contains("\\") || storedName.contains("..")) {
            throw new SecurityException("Invalid stored filename");
        }
        Path root = storageRoot.toAbsolutePath().normalize();
        Path resolved = root.resolve(storedName).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new SecurityException("Path escapes storage root");
        }
        return resolved;
    }

    public static ValidatedResult validateAndFinalize(
            Path storageRoot,
            Path tempFile,
            String sanitizedOriginalName,
            long sizeBytes) throws IOException {
        if (sizeBytes <= 0) {
            throw new ServiceException(ErrorCodes.EMPTY_FILE, "Empty files are not allowed");
        }

        byte[] head = readHead(tempFile, 16);
        String ext = extractExtension(sanitizedOriginalName);
        String detectedMime;
        String format;

        if (isJpeg(head)) {
            detectedMime = "image/jpeg";
            format = "jpg";
        } else if (isPng(head)) {
            detectedMime = "image/png";
            format = "png";
        } else if (isPdf(head)) {
            detectedMime = "application/pdf";
            format = "pdf";
        } else if (isZip(head)) {
            validateDocxZip(tempFile);
            detectedMime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            format = "docx";
        } else if (isValidUtf8Text(tempFile)) {
            detectedMime = "text/plain";
            format = "txt";
        } else {
            throw new ServiceException(ErrorCodes.UNSUPPORTED_TYPE, "Unsupported or unrecognized file content");
        }

        if (ext != null && !extensionMatches(ext, format)) {
            throw new ServiceException(ErrorCodes.UNSUPPORTED_TYPE,
                    "File extension does not match detected content type");
        }

        if ("jpg".equals(format) || "png".equals(format)) {
            return processImage(storageRoot, tempFile, format, detectedMime);
        }

        String finalName = randomStoredName();
        Path finalPath = resolveInsideStorage(storageRoot, finalName);
        Files.move(tempFile, finalPath);
        return new ValidatedResult(detectedMime, format, finalPath, Files.size(finalPath), null);
    }

    private static ValidatedResult processImage(Path storageRoot, Path tempFile, String format, String mime)
            throws IOException {
        BufferedImage decoded;
        try (ImageInputStream iis = ImageIO.createImageInputStream(tempFile.toFile())) {
            if (iis == null) {
                throw new ServiceException(ErrorCodes.INVALID_FILE, "Corrupt or unreadable image");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                throw new ServiceException(ErrorCodes.INVALID_FILE, "Unsupported image encoding");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || (long) w * (long) h > MAX_IMAGE_PIXELS) {
                    throw new ServiceException(ErrorCodes.INVALID_FILE,
                            "Image dimensions exceed allowed pixel limit");
                }
                decoded = reader.read(0);
                if (decoded == null) {
                    throw new ServiceException(ErrorCodes.INVALID_FILE, "Failed to decode image");
                }
            } catch (ServiceException se) {
                throw se;
            } catch (Exception e) {
                throw new ServiceException(ErrorCodes.INVALID_FILE, "Corrupt image file");
            } finally {
                reader.dispose();
            }
        }

        int imageType = "png".equals(format) && decoded.getColorModel().hasAlpha()
                ? BufferedImage.TYPE_INT_ARGB
                : BufferedImage.TYPE_INT_RGB;
        BufferedImage clean = new BufferedImage(decoded.getWidth(), decoded.getHeight(), imageType);
        Graphics2D g = clean.createGraphics();
        try {
            g.drawImage(decoded, 0, 0, null);
        } finally {
            g.dispose();
        }

        String finalName = randomStoredName();
        Path finalPath = resolveInsideStorage(storageRoot, finalName);
        try (OutputStream out = Files.newOutputStream(finalPath)) {
            if (!ImageIO.write(clean, format, out)) {
                throw new ServiceException(ErrorCodes.INVALID_FILE, "Failed to re-encode image");
            }
        }

        BufferedImage thumb = createThumbnail(clean);
        String thumbName = randomStoredName();
        Path thumbPath = resolveInsideStorage(storageRoot, thumbName);
        try (OutputStream out = Files.newOutputStream(thumbPath)) {
            ImageIO.write(thumb, format, out);
        }
        Files.deleteIfExists(tempFile);
        return new ValidatedResult(mime, format, finalPath, Files.size(finalPath), thumbPath);
    }

    private static BufferedImage createThumbnail(BufferedImage src) {
        int w = src.getWidth();
        int h = src.getHeight();
        double scale = Math.min(1.0, Math.min((double) THUMB_MAX_DIM / w, (double) THUMB_MAX_DIM / h));
        int tw = Math.max(1, (int) Math.round(w * scale));
        int th = Math.max(1, (int) Math.round(h * scale));
        int type = src.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage dst = new BufferedImage(tw, th, type);
        Graphics2D g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, tw, th, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static void validateDocxZip(Path tempFile) throws IOException {
        boolean hasContentTypes = false;
        boolean hasWordEntry = false;
        int entries = 0;
        long totalUncompressed = 0L;
        byte[] buf = new byte[8192];

        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(Files.newInputStream(tempFile)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > DOCX_MAX_ENTRIES) {
                    throw new ServiceException(ErrorCodes.INVALID_FILE, "DOCX archive contains too many entries");
                }
                String name = entry.getName();
                if ("[Content_Types].xml".equals(name)) {
                    hasContentTypes = true;
                } else if (name != null && name.startsWith("word/")) {
                    hasWordEntry = true;
                }
                int read;
                while ((read = zis.read(buf)) > 0) {
                    totalUncompressed += read;
                    if (totalUncompressed > DOCX_MAX_UNCOMPRESSED_BYTES) {
                        throw new ServiceException(ErrorCodes.INVALID_FILE,
                                "DOCX uncompressed size exceeds safety limit");
                    }
                }
                zis.closeEntry();
            }
        } catch (ServiceException se) {
            throw se;
        } catch (Exception e) {
            throw new ServiceException(ErrorCodes.INVALID_FILE, "Invalid or corrupt DOCX archive");
        }

        if (!hasContentTypes || !hasWordEntry) {
            throw new ServiceException(ErrorCodes.UNSUPPORTED_TYPE,
                    "ZIP archive is not a valid DOCX document");
        }
    }

    private static boolean isValidUtf8Text(Path tempFile) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (InputStream in = new BufferedInputStream(Files.newInputStream(tempFile))) {
            int n;
            while ((n = in.read(buf)) > 0) {
                for (int i = 0; i < n; i++) {
                    if (buf[i] == 0) {
                        return false;
                    }
                }
                baos.write(buf, 0, n);
            }
        }
        var decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            decoder.decode(ByteBuffer.wrap(baos.toByteArray()));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static byte[] readHead(Path file, int len) throws IOException {
        byte[] buf = new byte[len];
        try (InputStream in = Files.newInputStream(file)) {
            int offset = 0;
            while (offset < len) {
                int r = in.read(buf, offset, len - offset);
                if (r < 0) {
                    break;
                }
                offset += r;
            }
            if (offset < len) {
                byte[] exact = new byte[offset];
                System.arraycopy(buf, 0, exact, 0, offset);
                return exact;
            }
            return buf;
        }
    }

    private static String extractExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot <= 0 || dot >= filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean extensionMatches(String ext, String format) {
        if ("jpg".equals(format)) {
            return "jpg".equals(ext) || "jpeg".equals(ext);
        }
        return format.equals(ext) || !KNOWN_EXTENSIONS.contains(ext) && false;
    }

    private static boolean isJpeg(byte[] h) {
        return h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF;
    }

    private static boolean isPng(byte[] h) {
        return h.length >= 8
                && (h[0] & 0xFF) == 0x89 && h[1] == 0x50 && h[2] == 0x4E && h[3] == 0x47
                && h[4] == 0x0D && h[5] == 0x0A && h[6] == 0x1A && h[7] == 0x0A;
    }

    private static boolean isPdf(byte[] h) {
        return h.length >= 5 && h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F' && h[4] == '-';
    }

    private static boolean isZip(byte[] h) {
        return h.length >= 4 && h[0] == 0x50 && h[1] == 0x4B && h[2] == 0x03 && h[3] == 0x04;
    }
}
