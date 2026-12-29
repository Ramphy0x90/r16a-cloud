package com.r16a.r16a_cloud.storage;

import java.util.Locale;

/**
 * Last part of a thumbnail key. It is derived from the type of the source file, so that a thumbnail can be found
 * without knowing it. The thumbnail itself may have another type: a HEIC source gives a JPEG stored as "png".
 */
public enum ThumbnailFormat {
    JPG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    GIF("gif", "image/gif");

    private static final String VIDEO_TYPE_PREFIX = "video/";

    private final String extension;
    private final String contentType;

    ThumbnailFormat(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    /**
     * Existing thumbnails are only found while this mapping stays the same.
     */
    public static ThumbnailFormat forSourceType(String contentType) {
        String type = contentType.toLowerCase(Locale.ROOT);
        if (type.startsWith(VIDEO_TYPE_PREFIX)) {
            return JPG;
        }
        return switch (type) {
            case "image/jpeg", "image/jpg", "image/bmp" -> JPG;
            case "image/gif" -> GIF;
            default -> PNG;
        };
    }

    public String extension() {
        return extension;
    }

    public String contentType() {
        return contentType;
    }
}
