package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailSize;

import java.util.UUID;

/**
 * Derives object keys. Keys are never stored and are built from ids only, never from user-provided names.
 */
public final class StorageKeys {

    private static final String OWNER_PREFIX = "users/%s/";
    private static final String THUMBNAIL_KEY = "thumbnails/%s_%s.%s";

    private StorageKeys() {
    }

    public static String file(UUID ownerId, UUID fileId) {
        return ownerPrefix(ownerId) + requireId(fileId, "fileId");
    }

    /**
     * Prefix of all files of a user, and of nothing else.
     */
    public static String ownerPrefix(UUID ownerId) {
        return OWNER_PREFIX.formatted(requireId(ownerId, "ownerId"));
    }

    public static String thumbnail(UUID fileId, ThumbnailSize size, ThumbnailFormat format) {
        return THUMBNAIL_KEY.formatted(requireId(fileId, "fileId"), size.queryValue(), format.extension());
    }

    private static UUID requireId(UUID id, String name) {
        if (id == null) {
            throw new IllegalArgumentException(name + " is required to build a storage key");
        }
        return id;
    }
}
