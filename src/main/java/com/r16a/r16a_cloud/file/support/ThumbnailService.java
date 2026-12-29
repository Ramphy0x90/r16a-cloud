package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.config.CacheConfig;
import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.ThumbnailFormat;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;

@Slf4j
@Service
public class ThumbnailService {

    private static final String VIDEO_FRAME_TYPE = "image/png";
    private static final String CONVERTED_HEIC_TYPE = "image/jpeg";

    private final FileRepository fileRepository;
    private final VideoFrameExtractor videoFrameExtractor;
    private final HeicConverter heicConverter;
    private final FileStorage fileStorage;
    private final TemporaryFiles temporaryFiles;
    private final ThumbnailStore thumbnailStore;
    /** Sources that need a local copy can be huge, so only a few are downloaded at the same time. */
    private final Semaphore downloadPermits;

    public ThumbnailService(
            FileRepository fileRepository,
            VideoFrameExtractor videoFrameExtractor,
            HeicConverter heicConverter,
            FileStorage fileStorage,
            TemporaryFiles temporaryFiles,
            ThumbnailStore thumbnailStore,
            @Value("${app.thumbnail.max-concurrent-downloads}") int maxConcurrentDownloads
    ) {
        if (maxConcurrentDownloads < 1) {
            throw new IllegalArgumentException("app.thumbnail.max-concurrent-downloads must be at least 1");
        }
        this.fileRepository = fileRepository;
        this.videoFrameExtractor = videoFrameExtractor;
        this.heicConverter = heicConverter;
        this.fileStorage = fileStorage;
        this.temporaryFiles = temporaryFiles;
        this.thumbnailStore = thumbnailStore;
        this.downloadPermits = new Semaphore(maxConcurrentDownloads);
    }

    @Cacheable(value = CacheConfig.THUMBNAILS,
            key = "T(com.r16a.r16a_cloud.file.support.ThumbnailStore).cacheKey(#id, #size)")
    public ThumbnailPayload downloadThumbnail(UUID id, ThumbnailSize size) {
        File file = fileRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("File", "id", id));

        if (file.isDirectory()) {
            throw new InvalidStorageRequestException("Cannot generate thumbnail for a directory.");
        }

        String contentType = mediaTypeOf(file.getName());
        if (!contentType.startsWith("image/") && !isVideo(contentType)) {
            log.warn("Unsupported content type '{}' for thumbnail of file {}", contentType, file.getName());
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "Thumbnails are only supported for image and video files.");
        }

        ThumbnailFormat format = ThumbnailFormat.forSourceType(contentType);
        StoredThumbnail thumbnail = thumbnailStore.find(id, size, format)
                .orElseGet(() -> generateAndStore(file, contentType, size, format));

        long lastModifiedEpochMs = file.getUpdatedAt().toEpochMilli();
        return new ThumbnailPayload(thumbnail.contentType(), thumbnail.content(), lastModifiedEpochMs,
                buildThumbnailETag(id, size, lastModifiedEpochMs, thumbnail.content().length));
    }

    private StoredThumbnail generateAndStore(File file, String contentType, ThumbnailSize size,
                                             ThumbnailFormat format) {
        StoredThumbnail source = isVideo(contentType) || isHeic(contentType)
                ? convertLocally(file, contentType)
                : new StoredThumbnail(readContent(file), contentType);
        StoredThumbnail thumbnail = tryBuildThumbnail(source.content(), source.contentType(), size.maxDimensionPx());

        thumbnailStore.save(file.getId(), size, format, thumbnail);
        if (!fileRepository.existsById(file.getId())) {
            // Deleted in the meantime, so its thumbnails were deleted before this one was stored.
            thumbnailStore.deleteAll(List.of(file.getId()));
        }
        return thumbnail;
    }

    private byte[] readContent(File file) {
        String key = StorageKeys.file(file.getOwner().getId(), file.getId());
        try (InputStream content = fileStorage.open(key)) {
            return content.readAllBytes();
        } catch (IOException ex) {
            throw new StorageException("Failed to read object: " + key, ex);
        }
    }

    /**
     * Does not wait for a free slot: waiting requests would use up threads and database connections.
     */
    private StoredThumbnail convertLocally(File file, String contentType) {
        if (!downloadPermits.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Too many thumbnails are being generated. Try again later.");
        }
        try (TemporaryFile source = temporaryFiles.download(file)) {
            return isVideo(contentType)
                    ? new StoredThumbnail(requireConverted(videoFrameExtractor.extractFrame(source.path()),
                            "Could not extract frame from video: " + file.getName()), VIDEO_FRAME_TYPE)
                    : new StoredThumbnail(requireConverted(heicConverter.convertToJpeg(source.path()),
                            "Could not convert HEIC image: " + file.getName()), CONVERTED_HEIC_TYPE);
        } finally {
            downloadPermits.release();
        }
    }

    private static byte[] requireConverted(byte[] image, String errorMessage) {
        if (image == null) {
            log.warn("{}", errorMessage);
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, errorMessage);
        }
        return image;
    }

    public String computeBlurHash(Path path) {
        try {
            String contentType = mediaTypeOf(path.getFileName().toString());
            BufferedImage image;
            if (isVideo(contentType)) {
                byte[] frame = videoFrameExtractor.extractFrame(path);
                if (frame == null) return null;
                image = ImageIO.read(new java.io.ByteArrayInputStream(frame));
            } else if (isHeic(contentType)) {
                byte[] jpeg = heicConverter.convertToJpeg(path);
                if (jpeg == null) return null;
                image = ImageIO.read(new java.io.ByteArrayInputStream(jpeg));
            } else if (contentType.startsWith("image/") && !isVectorOrUnsupportedForResize(contentType)) {
                try (InputStream in = Files.newInputStream(path)) {
                    image = ImageIO.read(in);
                }
            } else {
                return null;
            }
            if (image == null) return null;
            return BlurHashEncoder.encode(image, 4, 3);
        } catch (Exception ex) {
            log.warn("Failed to compute BlurHash for {}: {}", path, ex.getMessage());
            return null;
        }
    }

    private String buildThumbnailETag(UUID id, ThumbnailSize size, long lastModifiedEpochMs, int contentLength) {
        return "\"" + id + ":" + size.queryValue() + ":" + lastModifiedEpochMs + ":" + contentLength + "\"";
    }

    private StoredThumbnail tryBuildThumbnail(byte[] originalContent, String contentType, int maxDimensionPx) {
        if (isVectorOrUnsupportedForResize(contentType)) {
            return new StoredThumbnail(originalContent, contentType);
        }

        try (ByteArrayInputStream input = new ByteArrayInputStream(originalContent);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            BufferedImage source = ImageIO.read(input);
            if (source == null) {
                return new StoredThumbnail(originalContent, contentType);
            }

            int sourceWidth = source.getWidth();
            int sourceHeight = source.getHeight();
            int largestDimension = Math.max(sourceWidth, sourceHeight);
            if (largestDimension <= maxDimensionPx) {
                return new StoredThumbnail(originalContent, contentType);
            }

            double ratio = (double) maxDimensionPx / largestDimension;
            int targetWidth = Math.max(1, (int) Math.round(sourceWidth * ratio));
            int targetHeight = Math.max(1, (int) Math.round(sourceHeight * ratio));
            int bufferedType = source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
            BufferedImage resized = new BufferedImage(targetWidth, targetHeight, bufferedType);

            Graphics2D graphics = resized.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
            } finally {
                graphics.dispose();
            }

            String outputFormat = resolveOutputFormat(contentType, resized.getColorModel().hasAlpha());
            boolean writeOk = ImageIO.write(resized, outputFormat, output);
            if (!writeOk) {
                return new StoredThumbnail(originalContent, contentType);
            }

            return new StoredThumbnail(output.toByteArray(), resolveContentTypeFromOutputFormat(outputFormat));
        } catch (IOException ex) {
            log.warn("Failed to resize image, returning original content.", ex);
            return new StoredThumbnail(originalContent, contentType);
        }
    }

    private String mediaTypeOf(String fileName) {
        String contentType = ContentTypes.ofFileName(fileName);
        return ContentTypes.UNKNOWN.equals(contentType) ? guessContentTypeFromName(fileName) : contentType;
    }

    private String guessContentTypeFromName(String fileName) {
        String lower = fileName.toLowerCase();
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".avi")) return "video/x-msvideo";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".heic")) return "image/heic";
        if (lower.endsWith(".heif")) return "image/heif";
        return ContentTypes.UNKNOWN;
    }

    private boolean isVideo(String contentType) {
        return contentType.startsWith("video/");
    }

    private boolean isHeic(String contentType) {
        return "image/heic".equalsIgnoreCase(contentType) || "image/heif".equalsIgnoreCase(contentType);
    }

    private boolean isVectorOrUnsupportedForResize(String contentType) {
        return "image/svg+xml".equalsIgnoreCase(contentType) || "image/avif".equalsIgnoreCase(contentType);
    }

    private String resolveOutputFormat(String contentType, boolean hasAlpha) {
        if ("image/jpeg".equalsIgnoreCase(contentType) || "image/jpg".equalsIgnoreCase(contentType)) {
            return "jpg";
        }
        if ("image/bmp".equalsIgnoreCase(contentType)) {
            return "bmp";
        }
        if ("image/gif".equalsIgnoreCase(contentType)) {
            return "gif";
        }
        if ("image/png".equalsIgnoreCase(contentType) || "image/webp".equalsIgnoreCase(contentType) || hasAlpha) {
            return "png";
        }
        return "jpg";
    }

    private String resolveContentTypeFromOutputFormat(String outputFormat) {
        return switch (outputFormat.toLowerCase()) {
            case "jpg", "jpeg" -> "image/jpeg";
            case "png" -> "image/png";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            default -> ContentTypes.UNKNOWN;
        };
    }

    public record ThumbnailPayload(
            String contentType,
            byte[] content,
            long lastModifiedEpochMs,
            String eTag
    ) implements java.io.Serializable {
        private static final long serialVersionUID = 1L;
    }

    public enum ThumbnailSize {
        SMALL("small", 200),
        MEDIUM("medium", 512),
        LARGE("large", 2048);

        private final String queryValue;
        private final int maxDimensionPx;

        ThumbnailSize(String queryValue, int maxDimensionPx) {
            this.queryValue = queryValue;
            this.maxDimensionPx = maxDimensionPx;
        }

        public String queryValue() {
            return queryValue;
        }

        public int maxDimensionPx() {
            return maxDimensionPx;
        }

        public static ThumbnailSize fromQueryValue(String raw) {
            if (raw == null || raw.isBlank()) {
                return SMALL;
            }
            for (ThumbnailSize value : values()) {
                if (value.queryValue.equalsIgnoreCase(raw)) {
                    return value;
                }
            }
            throw new InvalidStorageRequestException("Unsupported thumbnail size: " + raw);
        }
    }
}
