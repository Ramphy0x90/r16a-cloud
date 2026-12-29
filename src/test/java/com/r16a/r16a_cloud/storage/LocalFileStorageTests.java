package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LocalFileStorageTests {

    private static final String KEY = "users/owner/file";
    private static final String TEXT = "text/plain";

    @TempDir
    private Path tempDir;
    private Path root;
    private LocalFileStorage storage;

    @BeforeEach
    void setUp() {
        root = tempDir.resolve("root");
        storage = new LocalFileStorage(root);
    }

    @Test
    void creatingTheStorageDoesNotTouchTheDisk() {
        assertFalse(Files.exists(root));
    }

    @Test
    void putStoresContentUnderTheKey() throws IOException {
        put(KEY, "0123456789");

        assertEquals("0123456789", Files.readString(root.resolve(KEY)));
        assertEquals("0123456789", read(storage.open(KEY)));
    }

    @Test
    void putReplacesAnExistingObject() throws IOException {
        put(KEY, "old content");
        put(KEY, "new");

        assertEquals("new", read(storage.open(KEY)));
    }

    @Test
    void openRangeReturnsBothBoundsAndClampsTheEnd() throws IOException {
        put(KEY, "0123456789");

        assertEquals("234", read(storage.openRange(KEY, 2, 4)));
        assertEquals("89", read(storage.openRange(KEY, 8, 100)));
    }

    @Test
    void invalidRangesAreRejected() {
        put(KEY, "0123456789");

        assertThrows(IllegalArgumentException.class, () -> storage.openRange(KEY, -1, 4));
        assertThrows(IllegalArgumentException.class, () -> storage.openRange(KEY, 4, 3));
        assertThrows(StorageException.class, () -> storage.openRange(KEY, 10, 12));
    }

    @Test
    void statReturnsSizeAndModificationTime() throws IOException {
        put(KEY, "0123456789");

        StoredObjectInfo info = storage.stat(KEY).orElseThrow();

        assertEquals(10, info.size());
        assertEquals(Files.getLastModifiedTime(root.resolve(KEY)).toInstant(), info.lastModified());
    }

    @Test
    void statReturnsTheStoredContentType() throws IOException {
        assumeTrue(Files.getFileStore(tempDir).supportsFileAttributeView(UserDefinedFileAttributeView.class),
                "needs extended file attributes");
        put(KEY, "0123456789");

        assertEquals(TEXT, storage.stat(KEY).orElseThrow().contentType());
    }

    @Test
    void missingObjectsAndFoldersAreNotFound() {
        put(KEY, "content");

        for (String key : List.of("users/owner/missing", "users/owner")) {
            assertTrue(storage.stat(key).isEmpty());
            assertThrows(ResourceNotFoundException.class, () -> storage.open(key));
            assertThrows(ResourceNotFoundException.class, () -> storage.openRange(key, 0, 1));
        }
    }

    @Test
    void deleteRemovesTheObjectAndIgnoresMissingOnes() {
        put(KEY, "content");

        storage.delete(KEY);
        storage.delete(KEY);

        assertTrue(storage.stat(KEY).isEmpty());
    }

    @Test
    void deleteAllRemovesOnlyTheGivenObjects() {
        put("a", "1");
        put("b", "2");
        put("c", "3");

        storage.deleteAll(List.of("a", "missing", "b"));

        assertTrue(storage.stat("a").isEmpty());
        assertTrue(storage.stat("b").isEmpty());
        assertTrue(storage.stat("c").isPresent());
    }

    @Test
    void deletePrefixRemovesTheWholeTreeAndNothingElse() {
        put("users/1/a", "1");
        put("users/1/nested/b", "2");
        put("users/10/c", "3");

        storage.deletePrefix("users/1/");
        storage.deletePrefix("users/1/");

        assertTrue(storage.stat("users/1/a").isEmpty());
        assertTrue(storage.stat("users/1/nested/b").isEmpty());
        assertTrue(storage.stat("users/10/c").isPresent());
    }

    @ParameterizedTest
    @ValueSource(strings = {"./", "../", "../root-sibling/", "users/../", "users/../../outside/"})
    void prefixesThatReachTheRootOrLeaveItAreRejected(String prefix) throws IOException {
        put(KEY, "content");
        Path outside = Files.writeString(tempDir.resolve("outside"), "content");

        assertThrows(StorageException.class, () -> storage.deletePrefix(prefix));

        assertTrue(storage.stat(KEY).isPresent());
        assertTrue(Files.exists(outside));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/", "/etc/", "users/1"})
    void prefixesThatAreNotARelativeDirectoryAreRejected(String prefix) {
        assertThrows(IllegalArgumentException.class, () -> storage.deletePrefix(prefix));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ".", "../outside", "users/../../outside", "/etc/passwd", "../root-sibling/x", "a\0b"})
    void keysOutsideTheRootAreRejected(String key) {
        assertThrows(StorageException.class, () -> put(key, "x"));
        assertThrows(StorageException.class, () -> storage.open(key));
        assertThrows(StorageException.class, () -> storage.openRange(key, 0, 1));
        assertThrows(StorageException.class, () -> storage.stat(key));
        assertThrows(StorageException.class, () -> storage.delete(key));
        assertThrows(StorageException.class, () -> storage.deleteAll(List.of(key)));
    }

    @Test
    void failedPutKeepsTheOldObjectAndLeavesNoTempFile() throws IOException {
        put(KEY, "old content");
        InputStream failing = new SequenceInputStream(stream("partial"), new FailingInputStream());

        assertThrows(StorageException.class, () -> storage.put(KEY, failing, 100, TEXT));

        assertOnlyOldContentRemains();
    }

    @Test
    void putWithWrongLengthKeepsTheOldObject() throws IOException {
        put(KEY, "old content");

        assertThrows(StorageException.class, () -> storage.put(KEY, stream("short"), 100, TEXT));

        assertOnlyOldContentRemains();
    }

    @Test
    void objectIsNotVisibleUntilFullyWritten() {
        InputStream content = new ByteArrayInputStream("content".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public synchronized int read(byte[] buffer, int offset, int length) {
                assertTrue(storage.stat(KEY).isEmpty());
                return super.read(buffer, offset, length);
            }
        };

        storage.put(KEY, content, "content".length(), TEXT);

        assertTrue(storage.stat(KEY).isPresent());
    }

    private void assertOnlyOldContentRemains() throws IOException {
        assertEquals("old content", read(storage.open(KEY)));
        try (Stream<Path> files = Files.list(root.resolve(KEY).getParent())) {
            assertEquals(List.of(root.resolve(KEY)), files.toList());
        }
    }

    private void put(String key, String content) {
        storage.put(key, stream(content), content.length(), TEXT);
    }

    private static InputStream stream(String content) {
        return new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(InputStream content) throws IOException {
        try (content) {
            return new String(content.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static class FailingInputStream extends InputStream {
        @Override
        public int read() throws IOException {
            throw new IOException("connection lost");
        }
    }
}
