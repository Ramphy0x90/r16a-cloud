package com.r16a.r16a_cloud.storage;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the mapping that existing thumbnails were named with.
 */
class ThumbnailFormatTests {

    @ParameterizedTest
    @CsvSource({
            "image/jpeg, jpg", "image/jpg, jpg", "image/bmp, jpg", "video/mp4, jpg", "video/quicktime, jpg",
            "image/gif, gif", "IMAGE/GIF, gif",
            "image/png, png", "image/webp, png", "image/heic, png", "image/svg+xml, png", "image/avif, png"
    })
    void formatFollowsTheSourceType(String sourceType, String extension) {
        assertEquals(extension, ThumbnailFormat.forSourceType(sourceType).extension());
    }
}
