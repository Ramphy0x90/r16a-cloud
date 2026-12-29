package com.r16a.r16a_cloud.storage;

/**
 * Formats under which ThumbnailService caches thumbnails.
 */
public enum ThumbnailFormat {
    JPG("jpg"),
    PNG("png"),
    GIF("gif");

    private final String extension;

    ThumbnailFormat(String extension) {
        this.extension = extension;
    }

    public String extension() {
        return extension;
    }
}
