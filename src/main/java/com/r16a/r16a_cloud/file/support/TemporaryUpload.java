package com.r16a.r16a_cloud.file.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Local copy of an upload, for the metadata tools that need a real file. It keeps the original name because they
 * detect the type by extension. Removed on close.
 */
@Slf4j
public final class TemporaryUpload implements AutoCloseable {

    private static final String DIRECTORY_PREFIX = "upload-";

    private final Path directory;
    private final Path path;

    /**
     * @param fileName a single path segment
     */
    public TemporaryUpload(MultipartFile upload, String fileName) throws IOException {
        directory = Files.createTempDirectory(DIRECTORY_PREFIX);
        path = directory.resolve(fileName);
        try {
            upload.transferTo(path.toFile());
        } catch (IOException | RuntimeException ex) {
            close();
            throw ex;
        }
    }

    public Path path() {
        return path;
    }

    @Override
    public void close() {
        try {
            FileSystemUtils.deleteRecursively(directory);
        } catch (IOException ex) {
            log.warn("Failed to delete temporary upload {}", directory, ex);
        }
    }
}
