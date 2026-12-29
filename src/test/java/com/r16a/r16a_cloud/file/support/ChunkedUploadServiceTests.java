package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.NewFile;
import com.r16a.r16a_cloud.file.dto.ChunkUploadInitRequest;
import com.r16a.r16a_cloud.storage.StorageProperties;
import com.r16a.r16a_cloud.storage.StorageType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChunkedUploadServiceTests {

    private static final int PART_SIZE = 4;
    private static final String CONTENT = "012345";
    private static final String FILE_NAME = "photo.jpg";

    @Mock
    private FileLocationPolicy fileLocationPolicy;
    @Mock
    private FileCreationService fileCreationService;

    @TempDir
    private Path tempDir;

    private final UUID ownerId = UUID.randomUUID();
    private ChunkedUploadService service;

    @BeforeEach
    void setUp() {
        service = new ChunkedUploadService(
                new StorageProperties(StorageType.LOCAL, tempDir, null, null), fileLocationPolicy, fileCreationService);
        ReflectionTestUtils.setField(service, "chunkDefaultPartSizeBytes", PART_SIZE);
        ReflectionTestUtils.setField(service, "chunkMinPartSizeBytes", 1);
        ReflectionTestUtils.setField(service, "chunkMaxPartSizeBytes", PART_SIZE);
        ReflectionTestUtils.setField(service, "chunkSessionTtlHours", 48L);
    }

    @Test
    void completeStoresTheAssembledFileUnderItsNameAndRemovesTheSession() throws IOException {
        UUID uploadId = uploadAllParts();
        when(fileCreationService.createFile(any(), any())).thenAnswer(invocation -> {
            Path source = invocation.getArgument(1);
            assertTrue(source.startsWith(tempDir));
            assertEquals(FILE_NAME, source.getFileName().toString());
            assertEquals(CONTENT, Files.readString(source));
            return null;
        });

        service.completeChunkedUpload(uploadId, ownerId);

        verify(fileCreationService).createFile(any(), any());
        assertTrue(sessions().isEmpty());
    }

    @Test
    void emptyFileNeedsNoParts() {
        UUID uploadId = init(FILE_NAME, 0);

        service.completeChunkedUpload(uploadId, ownerId);

        verify(fileCreationService).createEmptyFile(new NewFile(ownerId, null, FILE_NAME, null, null, Set.of()));
    }

    @Test
    void failedCompletionKeepsTheSessionForARetry() throws IOException {
        UUID uploadId = uploadAllParts();
        when(fileCreationService.createFile(any(), any()))
                .thenThrow(new StorageException("storage is down"))
                .thenReturn(null);

        assertThrows(StorageException.class, () -> service.completeChunkedUpload(uploadId, ownerId));
        assertEquals(1, sessions().size());
        service.completeChunkedUpload(uploadId, ownerId);

        assertTrue(sessions().isEmpty());
    }

    @Test
    void completionCannotRunTwiceAtTheSameTime() throws IOException {
        UUID uploadId = uploadAllParts();
        when(fileCreationService.createFile(any(), any())).thenAnswer(invocation -> {
            assertThrows(InvalidStorageRequestException.class, () -> service.completeChunkedUpload(uploadId, ownerId));
            return null;
        });

        service.completeChunkedUpload(uploadId, ownerId);

        verify(fileCreationService).createFile(any(), any());
    }

    @Test
    void missingSessionIsNotFound() {
        assertSessionNotFound(UUID.randomUUID());
    }

    @Test
    void sessionWithoutItsStateFileIsNotFound() throws IOException {
        UUID uploadId = init(FILE_NAME, CONTENT.length());
        Files.delete(sessions().getFirst().resolve("session.json"));

        assertSessionNotFound(uploadId);
    }

    @Test
    void lostDataIsAClientError() throws IOException {
        UUID uploadId = uploadAllParts();
        Files.delete(sessions().getFirst().resolve("data").resolve(FILE_NAME));

        assertThrows(InvalidStorageRequestException.class, () -> service.completeChunkedUpload(uploadId, ownerId));
    }

    @Test
    void wrongPartSizesAndEarlyCompletionAreClientErrors() {
        UUID uploadId = init(FILE_NAME, CONTENT.length());

        assertThrows(InvalidStorageRequestException.class, () -> uploadPart(uploadId, "012"));
        assertThrows(InvalidStorageRequestException.class, () -> uploadPart(uploadId, "01234"));
        assertThrows(InvalidStorageRequestException.class, () -> service.completeChunkedUpload(uploadId, ownerId));
        assertEquals(0, service.getChunkedUploadStatus(uploadId, ownerId).receivedBytes());
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", ".", "folder/..", "/", " "})
    void namesThatAreNotAFileAreRejected(String name) throws IOException {
        assertThrows(InvalidStorageRequestException.class, () -> init(name, CONTENT.length()));

        assertTrue(sessions().isEmpty());
    }

    @Test
    void cancelRemovesTheSession() throws IOException {
        UUID uploadId = init(FILE_NAME, CONTENT.length());

        service.cancelChunkedUpload(uploadId, ownerId);

        assertTrue(sessions().isEmpty());
    }

    @Test
    void expiryRemovesOldSessionsButNothingElseInTheTempDirectory() throws IOException {
        Path foreign = Files.createDirectory(tempDir.resolve("another-program"));
        init(FILE_NAME, CONTENT.length());

        service.deleteExpiredChunkUploadSessions();
        assertEquals(1, sessions().size());
        ReflectionTestUtils.setField(service, "chunkSessionTtlHours", -1L);
        service.deleteExpiredChunkUploadSessions();

        assertTrue(sessions().isEmpty());
        assertTrue(Files.exists(foreign));
    }

    @Test
    void erasureRemovesOnlyTheSessionsOfThatUser() {
        UUID uploadId = init(FILE_NAME, CONTENT.length());
        UUID otherOwner = UUID.randomUUID();
        UUID otherUpload = service.initChunkedUpload(new ChunkUploadInitRequest(
                otherOwner, null, FILE_NAME, 1, null, null, null, null), otherOwner).uploadId();

        service.deleteSessionsOwnedBy(ownerId);

        assertSessionNotFound(uploadId);
        assertEquals(1, service.getChunkedUploadStatus(otherUpload, otherOwner).totalSize());
    }

    private void assertSessionNotFound(UUID uploadId) {
        assertThrows(ResourceNotFoundException.class, () -> uploadPart(uploadId, "0123"));
        assertThrows(ResourceNotFoundException.class, () -> service.getChunkedUploadStatus(uploadId, ownerId));
        assertThrows(ResourceNotFoundException.class, () -> service.completeChunkedUpload(uploadId, ownerId));
        assertThrows(ResourceNotFoundException.class, () -> service.cancelChunkedUpload(uploadId, ownerId));
    }

    private UUID init(String name, long size) {
        return service.initChunkedUpload(
                new ChunkUploadInitRequest(ownerId, null, name, size, null, null, null, null), ownerId).uploadId();
    }

    private UUID uploadAllParts() {
        UUID uploadId = init(FILE_NAME, CONTENT.length());
        uploadPart(uploadId, CONTENT.substring(0, PART_SIZE));
        uploadPart(uploadId, CONTENT.substring(PART_SIZE));
        return uploadId;
    }

    private void uploadPart(UUID uploadId, String part) {
        service.uploadChunk(uploadId, ownerId, new ByteArrayInputStream(part.getBytes(StandardCharsets.UTF_8)));
    }

    private List<Path> sessions() throws IOException {
        Path root = tempDir.resolve("r16a-chunk-sessions");
        if (!Files.exists(root)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.list(root)) {
            return paths.toList();
        }
    }
}
