package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.StorageException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.FileSystemUtils;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.Collection;
import java.util.Optional;

/**
 * Keeps each object in a file under a root directory. Meant for development and tests.
 * The content type is kept in an extended file attribute, where the file system supports it.
 */
@Slf4j
public class LocalFileStorage implements FileStorage {

    private static final String CONTENT_TYPE_ATTRIBUTE = "content-type";
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final String TEMP_PREFIX = ".put-";
    private static final String TEMP_SUFFIX = ".tmp";

    private final Path root;

    /**
     * Does not touch the disk: the root is created by the first {@link #put}.
     */
    public LocalFileStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public void put(String key, InputStream content, long contentLength, String contentType) {
        Path target = resolve(key);
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), TEMP_PREFIX, TEMP_SUFFIX);
            try {
                long written = Files.copy(content, temp, StandardCopyOption.REPLACE_EXISTING);
                if (written != contentLength) {
                    throw new StorageException("Expected %d bytes but got %d for object: %s"
                            .formatted(contentLength, written, key));
                }
                writeContentType(temp, contentType);
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException ex) {
            throw new StorageException("Failed to store object: " + key, ex);
        }
    }

    @Override
    public InputStream open(String key) {
        return Channels.newInputStream(openChannel(key));
    }

    @Override
    public InputStream openRange(String key, long start, long endInclusive) {
        ByteRange range = new ByteRange(start, endInclusive);
        SeekableByteChannel channel = openChannel(key);
        try {
            seek(channel, range.start());
        } catch (IOException ex) {
            closeAfterFailure(channel, ex);
            throw new StorageException("Failed to read range of object: " + key, ex);
        }
        return new CountdownInputStream(Channels.newInputStream(channel), range.length());
    }

    @Override
    public Optional<StoredObjectInfo> stat(String key) {
        Path path = resolve(key);
        try {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) {
                return Optional.empty();
            }
            return Optional.of(new StoredObjectInfo(
                    attributes.size(), readContentType(path), attributes.lastModifiedTime().toInstant()));
        } catch (NoSuchFileException ex) {
            return Optional.empty();
        } catch (IOException ex) {
            throw new StorageException("Failed to read object metadata: " + key, ex);
        }
    }

    @Override
    public void delete(String key) {
        Path path = resolve(key);
        if (Files.isDirectory(path)) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            throw new StorageException("Failed to delete object: " + key, ex);
        }
    }

    @Override
    public void deleteAll(Collection<String> keys) {
        keys.forEach(this::delete);
    }

    @Override
    public void deletePrefix(String prefix) {
        Path directory = resolve(new KeyPrefix(prefix).value());
        try {
            FileSystemUtils.deleteRecursively(directory);
        } catch (IOException ex) {
            throw new StorageException("Failed to delete objects under: " + prefix, ex);
        }
    }

    private Path resolve(String key) {
        Path path;
        try {
            path = root.resolve(key).normalize();
        } catch (InvalidPathException ex) {
            throw new StorageException("Invalid storage key", ex);
        }
        if (path.equals(root) || !path.startsWith(root)) {
            throw new StorageException("Storage key is outside the storage root: " + key);
        }
        return path;
    }

    private SeekableByteChannel openChannel(String key) {
        Path path = resolve(key);
        if (!Files.isRegularFile(path)) {
            throw new StoredObjectNotFoundException(key);
        }
        try {
            return Files.newByteChannel(path);
        } catch (NoSuchFileException ex) {
            throw new StoredObjectNotFoundException(key);
        } catch (IOException ex) {
            throw new StorageException("Failed to read object: " + key, ex);
        }
    }

    private static void seek(SeekableByteChannel channel, long position) throws IOException {
        if (position >= channel.size()) {
            throw new EOFException("Range starts past the end of the object");
        }
        channel.position(position);
    }

    private static void closeAfterFailure(SeekableByteChannel channel, Exception failure) {
        try {
            channel.close();
        } catch (IOException ex) {
            failure.addSuppressed(ex);
        }
    }

    private static void writeContentType(Path path, String contentType) {
        UserDefinedFileAttributeView attributes = userAttributes(path);
        if (attributes == null || contentType == null) {
            return;
        }
        try {
            attributes.write(CONTENT_TYPE_ATTRIBUTE, StandardCharsets.UTF_8.encode(contentType));
        } catch (IOException ex) {
            log.debug("File system cannot store the content type: {}", ex.getMessage());
        }
    }

    private static String readContentType(Path path) {
        UserDefinedFileAttributeView attributes = userAttributes(path);
        if (attributes == null) {
            return DEFAULT_CONTENT_TYPE;
        }
        try {
            if (!attributes.list().contains(CONTENT_TYPE_ATTRIBUTE)) {
                return DEFAULT_CONTENT_TYPE;
            }
            ByteBuffer value = ByteBuffer.allocate(attributes.size(CONTENT_TYPE_ATTRIBUTE));
            attributes.read(CONTENT_TYPE_ATTRIBUTE, value);
            return StandardCharsets.UTF_8.decode(value.flip()).toString();
        } catch (IOException ex) {
            log.debug("File system cannot read the content type: {}", ex.getMessage());
            return DEFAULT_CONTENT_TYPE;
        }
    }

    private static UserDefinedFileAttributeView userAttributes(Path path) {
        return Files.getFileAttributeView(path, UserDefinedFileAttributeView.class);
    }
}
