package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.StorageProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Makes local copies for the tools that need a real file. They detect the type by extension, so it is kept.
 */
@Component
@RequiredArgsConstructor
public class TemporaryFiles {

    private static final String DIRECTORY_PREFIX = "r16a-";
    private static final String DOWNLOAD_NAME = "content";

    private final StorageProperties storageProperties;
    private final FileStorage fileStorage;

    /**
     * @param fileName a single path segment
     */
    public TemporaryFile fromUpload(MultipartFile upload, String fileName) {
        return create(fileName, path -> upload.transferTo(path.toFile()));
    }

    public TemporaryFile download(File file) {
        String key = StorageKeys.file(file.getOwner().getId(), file.getId());
        // Not the full name: it may be no valid file name on this system.
        String extension = StringUtils.getFilenameExtension(file.getName());
        String fileName = StringUtils.hasText(extension) ? DOWNLOAD_NAME + "." + extension : DOWNLOAD_NAME;
        return create(fileName, path -> {
            try (InputStream content = fileStorage.open(key)) {
                Files.copy(content, path);
            }
        });
    }

    private TemporaryFile create(String fileName, ContentWriter writer) {
        TemporaryFile temporary;
        try {
            Path tempDir = Files.createDirectories(storageProperties.tempDir());
            temporary = new TemporaryFile(Files.createTempDirectory(tempDir, DIRECTORY_PREFIX).resolve(fileName));
        } catch (IOException ex) {
            throw new StorageException("Failed to create a temporary file", ex);
        }
        try {
            writer.writeTo(temporary.path());
            return temporary;
        } catch (IOException ex) {
            temporary.close();
            throw new StorageException("Failed to write temporary file: " + temporary.path(), ex);
        } catch (RuntimeException ex) {
            temporary.close();
            throw ex;
        }
    }

    @FunctionalInterface
    private interface ContentWriter {
        void writeTo(Path path) throws IOException;
    }
}
