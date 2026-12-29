package com.r16a.r16a_cloud.file.support;

import lombok.extern.slf4j.Slf4j;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Path;

/**
 * A file alone in its own temp directory. Closing it deletes both.
 */
@Slf4j
public final class TemporaryFile implements AutoCloseable {

    private final Path path;

    TemporaryFile(Path path) {
        this.path = path;
    }

    public Path path() {
        return path;
    }

    @Override
    public void close() {
        try {
            FileSystemUtils.deleteRecursively(path.getParent());
        } catch (IOException ex) {
            log.warn("Failed to delete temporary file {}", path, ex);
        }
    }
}
