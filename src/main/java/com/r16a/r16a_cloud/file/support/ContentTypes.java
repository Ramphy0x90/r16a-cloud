package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.StorageException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ContentTypes {

    public static final String UNKNOWN = "application/octet-stream";

    private ContentTypes() {
    }

    /**
     * Detects the type by file extension only.
     */
    public static String ofFileName(String fileName) {
        try {
            String contentType = Files.probeContentType(Path.of(fileName));
            return contentType == null || contentType.isBlank() ? UNKNOWN : contentType;
        } catch (IOException ex) {
            throw new StorageException("Failed to detect the content type of: " + fileName, ex);
        }
    }
}
