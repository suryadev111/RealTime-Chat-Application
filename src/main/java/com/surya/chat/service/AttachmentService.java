package com.surya.chat.service;

import com.surya.chat.dao.AttachmentDao;
import com.surya.chat.dao.BlockDao;
import com.surya.chat.dao.GroupDao;
import com.surya.chat.dao.UserDao;
import com.surya.chat.model.Attachment;
import com.surya.chat.model.User;
import com.surya.chat.network.RateLimiter;
import com.surya.chat.protocol.ErrorCodes;
import com.surya.chat.util.Config;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Business logic for attachment uploads, streamed validation, authorization, downloads,
 * soft-delete cleanup, and orphan expiration.
 */
public class AttachmentService {

    private static final Logger LOGGER = Logger.getLogger(AttachmentService.class.getName());

    public record DownloadTarget(
            Attachment attachment,
            Path filePath,
            boolean inlinePreview
    ) {
    }

    private final AttachmentDao attachmentDao;
    private final GroupDao groupDao;
    private final RateLimiter rateLimiter;
    private final Path storageRoot;
    private final long maxBytes;
    private final Duration orphanTtl;
    private final int maxConcurrentUploadsPerUser;
    private final Clock clock;
    private final ConcurrentHashMap<Integer, AtomicInteger> activeUploadsByUser = new ConcurrentHashMap<>();
    private UserDao userDao;
    private BlockDao blockDao;

    public AttachmentService(
            AttachmentDao attachmentDao,
            GroupDao groupDao,
            RateLimiter rateLimiter,
            Config config,
            Clock clock) throws IOException {
        this.attachmentDao = attachmentDao;
        this.groupDao = groupDao;
        this.rateLimiter = rateLimiter;
        this.storageRoot = Path.of(config.getFileStorageDir()).toAbsolutePath().normalize();
        Files.createDirectories(storageRoot);
        this.maxBytes = config.getFileMaxBytes();
        this.orphanTtl = Duration.ofMinutes(Math.max(1, config.getFileOrphanTtlMinutes()));
        this.maxConcurrentUploadsPerUser = Math.max(1, config.getFileMaxConcurrentUploadsPerUser());
        this.clock = clock;
    }

    public void setProfileSupport(UserDao userDao, BlockDao blockDao) {
        this.userDao = userDao;
        this.blockDao = blockDao;
    }

    public Path getStorageRoot() {
        return storageRoot;
    }

    public Attachment uploadStream(
            User user,
            String remoteAddress,
            String rawFilename,
            long declaredContentLength,
            InputStream bodyStream) throws IOException, SQLException {
        long retryAfter = rateLimiter.checkAndRecordFileUpload(user.getId(), remoteAddress);
        if (retryAfter > 0) {
            throw new ServiceException(ErrorCodes.RATE_LIMITED,
                    "Too many file uploads. Try again in " + retryAfter + " seconds.");
        }
        if (declaredContentLength > maxBytes) {
            throw new ServiceException(ErrorCodes.FILE_TOO_LARGE,
                    "File exceeds maximum size of " + maxBytes + " bytes");
        }
        if (declaredContentLength == 0) {
            throw new ServiceException(ErrorCodes.EMPTY_FILE, "Empty files are not allowed");
        }

        AtomicInteger active = activeUploadsByUser.computeIfAbsent(user.getId(), k -> new AtomicInteger(0));
        if (active.incrementAndGet() > maxConcurrentUploadsPerUser) {
            active.decrementAndGet();
            throw new ServiceException(ErrorCodes.RATE_LIMITED,
                    "Too many concurrent uploads in progress");
        }

        Path tempFile = FileValidationService.resolveInsideStorage(
                storageRoot, "tmp_" + FileValidationService.randomStoredName());
        FileValidationService.ValidatedResult validated = null;
        try {
            MessageDigest sha256 = sha256Digest();
            long totalRead = 0L;
            byte[] buf = new byte[8192];
            try (OutputStream out = Files.newOutputStream(tempFile)) {
                int n;
                while ((n = bodyStream.read(buf)) >= 0) {
                    if (n == 0) {
                        continue;
                    }
                    totalRead += n;
                    if (totalRead > maxBytes) {
                        throw new ServiceException(ErrorCodes.FILE_TOO_LARGE,
                                "File exceeds maximum size of " + maxBytes + " bytes");
                    }
                    sha256.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }

            if (totalRead == 0) {
                throw new ServiceException(ErrorCodes.EMPTY_FILE, "Empty files are not allowed");
            }

            String safeName = FileValidationService.sanitizeOriginalName(rawFilename);
            validated = FileValidationService.validateAndFinalize(storageRoot, tempFile, safeName, totalRead);
            String digestHex = HexFormat.of().formatHex(sha256.digest());

            String id = UUID.randomUUID().toString();
            String storedName = validated.finalFile().getFileName().toString();
            String thumbName = validated.thumbFile() != null ? validated.thumbFile().getFileName().toString() : null;
            Attachment att = new Attachment(
                    id,
                    user.getId(),
                    safeName,
                    storedName,
                    thumbName,
                    validated.mimeType(),
                    validated.finalSizeBytes(),
                    digestHex,
                    false,
                    null,
                    clock.instant()
            );
            attachmentDao.insert(att);
            LOGGER.info("Stored attachment id=" + id + " type=" + att.mimeType() + " size=" + att.sizeBytes());
            return att;
        } catch (Throwable t) {
            deleteQuietly(tempFile);
            if (validated != null) {
                deleteQuietly(validated.finalFile());
                deleteQuietly(validated.thumbFile());
            }
            if (t instanceof ServiceException se) {
                throw se;
            }
            if (t instanceof IOException ioe) {
                throw ioe;
            }
            if (t instanceof SQLException sqle) {
                throw sqle;
            }
            throw new IOException("Upload failed", t);
        } finally {
            if (active.decrementAndGet() <= 0) {
                activeUploadsByUser.remove(user.getId(), active);
            }
        }
    }

    public DownloadTarget authorizeAndGetDownload(User user, String attachmentId, boolean thumbnail)
            throws SQLException {
        if (attachmentId == null || attachmentId.isBlank()) {
            throw new ServiceException(ErrorCodes.BAD_REQUEST, "Invalid attachment id");
        }
        Attachment att = attachmentDao.findById(attachmentId)
                .orElseThrow(() -> new ServiceException(ErrorCodes.NOT_FOUND, "Attachment not found"));
        if (att.deletedAt() != null) {
            throw new ServiceException(ErrorCodes.GONE, "Attachment has been deleted");
        }

        Optional<AttachmentDao.MessageLink> linkOpt = attachmentDao.findMessageLink(attachmentId);
        if (linkOpt.isEmpty()) {
            if (att.uploaderId() != user.getId()) {
                boolean isProfileAvatar = false;
                if (userDao != null) {
                    Optional<User> ownerOpt = userDao.findById(att.uploaderId());
                    if (ownerOpt.isPresent()
                            && attachmentId.equals(ownerOpt.get().getAvatarAttachmentId())
                            && (blockDao == null || !blockDao.isBlockedEitherWay(user.getId(), ownerOpt.get().getId()))) {
                        isProfileAvatar = true;
                    }
                }
                if (!isProfileAvatar) {
                    throw new ServiceException(ErrorCodes.FORBIDDEN, "Access denied to attachment");
                }
            }
        } else {
            AttachmentDao.MessageLink link = linkOpt.get();
            if (link.messageDeletedAt() != null) {
                throw new ServiceException(ErrorCodes.GONE, "Attachment has been deleted");
            }
            if (link.receiverId() != null) {
                if (user.getId() != link.senderId() && user.getId() != link.receiverId()) {
                    throw new ServiceException(ErrorCodes.FORBIDDEN, "Access denied to attachment");
                }
            } else if (link.groupId() != null) {
                if (!groupDao.isMember(link.groupId(), user.getId())) {
                    throw new ServiceException(ErrorCodes.FORBIDDEN, "Not a member of the group");
                }
            } else {
                throw new ServiceException(ErrorCodes.FORBIDDEN, "Access denied to attachment");
            }
        }

        String targetName = thumbnail ? att.thumbStoredName() : att.storedName();
        if (targetName == null || targetName.isBlank()) {
            throw new ServiceException(ErrorCodes.NOT_FOUND, "Thumbnail not available");
        }
        Path filePath;
        try {
            filePath = FileValidationService.resolveInsideStorage(storageRoot, targetName);
        } catch (SecurityException se) {
            throw new ServiceException(ErrorCodes.NOT_FOUND, "Attachment not found");
        }
        if (!Files.exists(filePath)) {
            throw new ServiceException(ErrorCodes.GONE, "Attachment file no longer exists");
        }
        boolean inline = thumbnail && ("image/png".equals(att.mimeType()) || "image/jpeg".equals(att.mimeType()));
        return new DownloadTarget(att, filePath, inline);
    }

    public void deleteAttachment(String attachmentId) throws SQLException {
        if (attachmentId == null || attachmentId.isBlank()) {
            return;
        }
        Optional<Attachment> opt = attachmentDao.findById(attachmentId);
        if (opt.isEmpty()) {
            return;
        }
        Attachment att = opt.get();
        attachmentDao.softDelete(attachmentId);
        deleteStoredFiles(att);
        LOGGER.info("Deleted attachment id=" + attachmentId);
    }

    public void deleteGroupAttachments(int groupId) throws SQLException {
        List<Attachment> list = attachmentDao.findAttachmentsInGroup(groupId);
        for (Attachment att : list) {
            attachmentDao.softDelete(att.id());
            deleteStoredFiles(att);
        }
    }

    public int cleanupOrphans() {
        try {
            Instant cutoff = clock.instant().minus(orphanTtl);
            List<Attachment> orphans = attachmentDao.findOrphansOlderThan(cutoff);
            int removed = 0;
            for (Attachment att : orphans) {
                deleteStoredFiles(att);
                attachmentDao.deleteRow(att.id());
                removed++;
            }
            if (removed > 0) {
                LOGGER.info("Cleaned up " + removed + " unattached expired upload(s)");
            }
            return removed;
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to clean up orphan attachments", e);
            return 0;
        }
    }

    private void deleteStoredFiles(Attachment att) {
        try {
            if (att.storedName() != null && !att.storedName().isBlank()) {
                deleteQuietly(FileValidationService.resolveInsideStorage(storageRoot, att.storedName()));
            }
            if (att.thumbStoredName() != null && !att.thumbStoredName().isBlank()) {
                deleteQuietly(FileValidationService.resolveInsideStorage(storageRoot, att.thumbStoredName()));
            }
        } catch (SecurityException ignored) {
        }
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
            }
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
