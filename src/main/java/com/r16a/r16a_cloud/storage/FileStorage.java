package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;

import java.io.InputStream;
import java.util.Collection;
import java.util.Optional;

/**
 * Stores binary objects under opaque keys (see {@link StorageKeys}).
 * Any backend failure is reported as a {@link StorageException}.
 */
public interface FileStorage {

    /**
     * Stores an object, replacing any existing one. The object only becomes visible once it is complete.
     *
     * @param content       read to its end but not closed
     * @param contentLength must be exactly the number of bytes in {@code content}
     */
    void put(String key, InputStream content, long contentLength, String contentType);

    /**
     * Opens an object for reading. The caller must close the stream.
     *
     * @throws ResourceNotFoundException if there is no such object
     */
    InputStream open(String key);

    /**
     * Opens part of an object for reading. The caller must close the stream.
     *
     * @param start        first byte, zero-based; must lie inside the object
     * @param endInclusive last byte; clamped to the end of the object
     * @throws ResourceNotFoundException if there is no such object
     */
    InputStream openRange(String key, long start, long endInclusive);

    /**
     * Returns the object's metadata, or empty if there is no such object.
     */
    Optional<StoredObjectInfo> stat(String key);

    /**
     * Deletes an object. Deleting a missing object is not an error.
     */
    void delete(String key);

    /**
     * Deletes many objects. Missing objects are not an error. Not atomic: on failure some may already be deleted.
     */
    void deleteAll(Collection<String> keys);

    /**
     * Deletes every object whose key starts with the prefix. Not atomic: on failure some may already be deleted.
     *
     * @param prefix must end with a slash
     */
    void deletePrefix(String prefix);
}
