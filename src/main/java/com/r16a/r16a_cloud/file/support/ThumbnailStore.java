package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.config.CacheConfig;
import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailSize;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.StoredObjectInfo;
import com.r16a.r16a_cloud.storage.ThumbnailFormat;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Keeps generated thumbnails. They can always be generated again, so no failure here is passed on.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ThumbnailStore {

    private static final String IMAGE_TYPE_PREFIX = "image/";

    private final FileStorage fileStorage;
    private final CacheManager cacheManager;

    /**
     * Key of a thumbnail in the {@link CacheConfig#THUMBNAILS} cache.
     */
    public static String cacheKey(UUID fileId, ThumbnailSize size) {
        return fileId + ":" + size.queryValue();
    }

    Optional<StoredThumbnail> find(UUID fileId, ThumbnailSize size, ThumbnailFormat format) {
        String key = StorageKeys.thumbnail(fileId, size, format);
        try {
            Optional<StoredObjectInfo> info = fileStorage.stat(key);
            if (info.isEmpty()) {
                return Optional.empty();
            }
            try (InputStream content = fileStorage.open(key)) {
                return Optional.of(new StoredThumbnail(content.readAllBytes(), contentType(info.get(), format)));
            }
        } catch (IOException | RuntimeException ex) {
            log.warn("Failed to read thumbnail {}, generating it again", key, ex);
            return Optional.empty();
        }
    }

    void save(UUID fileId, ThumbnailSize size, ThumbnailFormat format, StoredThumbnail thumbnail) {
        String key = StorageKeys.thumbnail(fileId, size, format);
        byte[] content = thumbnail.content();
        try {
            fileStorage.put(key, new ByteArrayInputStream(content), content.length, thumbnail.contentType());
        } catch (RuntimeException ex) {
            log.warn("Failed to store thumbnail {}", key, ex);
        }
    }

    /**
     * Deletes the thumbnails of these files in every size and format, stored and cached.
     */
    public void deleteAll(Collection<UUID> fileIds) {
        List<String> keys = new ArrayList<>();
        List<String> cacheKeys = new ArrayList<>();
        for (UUID fileId : fileIds) {
            for (ThumbnailSize size : ThumbnailSize.values()) {
                cacheKeys.add(cacheKey(fileId, size));
                for (ThumbnailFormat format : ThumbnailFormat.values()) {
                    keys.add(StorageKeys.thumbnail(fileId, size, format));
                }
            }
        }
        deleteObjects(keys, fileIds.size());
        evict(cacheKeys);
    }

    private void deleteObjects(List<String> keys, int fileCount) {
        try {
            fileStorage.deleteAll(keys);
        } catch (RuntimeException ex) {
            log.error("Failed to delete the thumbnails of {} files, some are now orphans", fileCount, ex);
        }
    }

    /**
     * Gives up at the first failure: with the cache down every further attempt would wait for the same timeout.
     * Plain evict would hide failures, because Redis runs it in the background.
     */
    private void evict(List<String> cacheKeys) {
        try {
            Cache cache = cacheManager.getCache(CacheConfig.THUMBNAILS);
            if (cache != null) {
                cacheKeys.forEach(cache::evictIfPresent);
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to evict thumbnails from the cache, they stay until they expire", ex);
        }
    }

    /**
     * The stored type is more reliable than the format, which is only a naming scheme.
     */
    private static String contentType(StoredObjectInfo info, ThumbnailFormat format) {
        String stored = info.contentType();
        return stored != null && stored.startsWith(IMAGE_TYPE_PREFIX) ? stored : format.contentType();
    }
}
