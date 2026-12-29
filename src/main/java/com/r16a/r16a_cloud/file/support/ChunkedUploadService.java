package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.NewFile;
import com.r16a.r16a_cloud.file.dto.*;
import com.r16a.r16a_cloud.storage.StorageProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChunkedUploadService {

    private static final JsonMapper SESSION_JSON = JsonMapper.builder().build();

    /** Named after the app, as the default parent is the shared system temp directory. */
    private static final String SESSIONS_DIRECTORY = "r16a-chunk-sessions";
    private static final String SESSION_FILE = "session.json";
    private static final String DATA_DIRECTORY = "data";

    private final StorageProperties storageProperties;
    private final FileLocationPolicy fileLocationPolicy;
    private final FileCreationService fileCreationService;
    private final Set<UUID> completingUploads = ConcurrentHashMap.newKeySet();

    @Value("${app.upload.chunk-default-part-size-bytes:8388608}")
    private int chunkDefaultPartSizeBytes;

    @Value("${app.upload.chunk-min-part-size-bytes:1048576}")
    private int chunkMinPartSizeBytes;

    @Value("${app.upload.chunk-max-part-size-bytes:67108864}")
    private int chunkMaxPartSizeBytes;

    @Value("${app.upload.chunk-session-ttl-hours:48}")
    private long chunkSessionTtlHours;

    public ChunkUploadInitResponse initChunkedUpload(ChunkUploadInitRequest request, UUID authenticatedUserId) {
        if (!request.ownerId().equals(authenticatedUserId)) {
            throw new AccessDeniedException("ownerId must match authenticated user");
        }

        if (request.totalSize() < 0) {
            throw new InvalidStorageRequestException("totalSize must be non-negative.");
        }

        String fileName = FileLocationPolicy.requireUploadName(request.fileName());
        File parent = fileLocationPolicy.requireParent(request.parentId(), request.ownerId());
        fileLocationPolicy.requireNameAvailable(fileName, parent, request.ownerId());

        int partSizeBytes = resolvePartSizeBytes(request.partSizeBytes());
        if (request.totalSize() > 0 && partSizeBytes <= 0) {
            throw new InvalidStorageRequestException("partSizeBytes must be positive when totalSize is positive.");
        }

        UUID uploadId = UUID.randomUUID();
        Path sessionDir = sessionDir(uploadId);
        try {
            Files.createDirectories(dataPath(sessionDir, fileName).getParent());
        } catch (IOException ex) {
            throw new StorageException("Failed to create chunk session directory: " + sessionDir, ex);
        }

        Set<UUID> sharedIds = request.sharedWithIds() != null ? request.sharedWithIds() : Set.of();
        ChunkUploadPersistedState state = new ChunkUploadPersistedState(
                uploadId,
                request.ownerId(),
                request.parentId(),
                fileName,
                request.totalSize(),
                partSizeBytes,
                0L,
                System.currentTimeMillis(),
                request.description(),
                request.visibility(),
                sharedIds
        );
        writeSessionState(sessionDir, state);
        return new ChunkUploadInitResponse(uploadId, partSizeBytes);
    }

    public void uploadChunk(UUID uploadId, UUID authenticatedUserId, InputStream body) {
        ChunkUploadPersistedState session = loadSessionOrThrow(uploadId);
        assertOwner(session, authenticatedUserId);

        if (session.totalSize() == 0) {
            throw new InvalidStorageRequestException("Cannot upload parts for a zero-byte file; call complete instead.");
        }

        long remaining = session.totalSize() - session.receivedBytes();
        if (remaining <= 0) {
            throw new InvalidStorageRequestException("All parts were received; call complete to finalize.");
        }

        long expectedThisPart = Math.min(session.partSizeBytes(), remaining);
        Path sessionDir = sessionDir(uploadId);
        Path dataPath = dataPath(sessionDir, session.fileName());
        long confirmedBefore = session.receivedBytes();
        long copied;

        try (OutputStream out = Files.newOutputStream(
                dataPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND
        )) {
            copied = copyExactStream(body, out, expectedThisPart);
            if (copied != expectedThisPart) {
                throw new InvalidStorageRequestException(
                        "Chunk too short: expected " + expectedThisPart + " bytes, got " + copied
                );
            }
            int extra = body.read();
            if (extra >= 0) {
                throw new InvalidStorageRequestException("Chunk body is larger than expected for this part.");
            }
        } catch (IOException ex) {
            rollbackPartialChunk(dataPath, confirmedBefore);
            throw new StorageException("Failed to append chunk data: " + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            rollbackPartialChunk(dataPath, confirmedBefore);
            throw ex;
        }

        long newReceived = confirmedBefore + copied;
        writeSessionState(sessionDir, session.withReceivedBytes(newReceived));
    }

    public ChunkUploadStatusResponse getChunkedUploadStatus(UUID uploadId, UUID authenticatedUserId) {
        ChunkUploadPersistedState session = loadSessionOrThrow(uploadId);
        assertOwner(session, authenticatedUserId);
        return new ChunkUploadStatusResponse(session.receivedBytes(), session.totalSize(), session.partSizeBytes());
    }

    /**
     * If this fails the session is kept, so the client can try again or cancel.
     */
    public FileResponse completeChunkedUpload(UUID uploadId, UUID authenticatedUserId) {
        // Storing a large file takes a while, and an impatient client may repeat the request.
        if (!completingUploads.add(uploadId)) {
            throw new InvalidStorageRequestException("The upload is already being completed.");
        }
        try {
            ChunkUploadPersistedState session = loadSessionOrThrow(uploadId);
            assertOwner(session, authenticatedUserId);
            requireAllReceived(session);
            FileResponse response = createFile(session);
            deleteCompletedSession(sessionDir(uploadId));
            return response;
        } finally {
            completingUploads.remove(uploadId);
        }
    }

    private static void requireAllReceived(ChunkUploadPersistedState session) {
        if (session.receivedBytes() != session.totalSize()) {
            throw new InvalidStorageRequestException(
                    "Incomplete upload: received " + session.receivedBytes() + " of " + session.totalSize() + " bytes."
            );
        }
    }

    private FileResponse createFile(ChunkUploadPersistedState session) {
        NewFile newFile = new NewFile(session.ownerId(), session.parentId(), session.fileName(),
                session.description(), session.visibility(), session.sharedWithIds());
        if (session.totalSize() == 0) {
            return fileCreationService.createEmptyFile(newFile);
        }

        Path dataPath = dataPath(sessionDir(session.uploadId()), session.fileName());
        requireAllData(dataPath, session.totalSize());
        return fileCreationService.createFile(newFile, dataPath);
    }

    private static void requireAllData(Path dataPath, long expectedSize) {
        try {
            if (!Files.isRegularFile(dataPath) || Files.size(dataPath) != expectedSize) {
                throw new InvalidStorageRequestException("The uploaded data was lost. Start the upload again.");
            }
        } catch (IOException ex) {
            throw new StorageException("Failed to read chunk data: " + dataPath, ex);
        }
    }

    /**
     * The file is already saved, so a leftover session must not fail the request. The expiry cleanup removes it.
     */
    private void deleteCompletedSession(Path sessionDir) {
        try {
            deleteDirectory(sessionDir);
        } catch (StorageException ex) {
            log.warn("Failed to delete completed chunk session {}", sessionDir, ex);
        }
    }

    public void cancelChunkedUpload(UUID uploadId, UUID authenticatedUserId) {
        ChunkUploadPersistedState session = loadSessionOrThrow(uploadId);
        assertOwner(session, authenticatedUserId);
        deleteDirectory(sessionDir(uploadId));
    }

    public void deleteExpiredChunkUploadSessions() {
        Path root = sessionsRoot();
        if (!Files.isDirectory(root)) {
            return;
        }
        long cutoffMs = Instant.now().minus(chunkSessionTtlHours, ChronoUnit.HOURS).toEpochMilli();
        try (Stream<Path> stream = Files.list(root)) {
            stream.filter(Files::isDirectory).forEach(dir -> {
                try {
                    Path sessionFile = dir.resolve(SESSION_FILE);
                    if (!Files.isRegularFile(sessionFile)) {
                        deleteDirectory(dir);
                        return;
                    }
                    ChunkUploadPersistedState s = readSessionState(dir);
                    if (s.createdAtEpochMs() < cutoffMs) {
                        deleteDirectory(dir);
                    }
                } catch (Exception ex) {
                    log.warn("Failed to clean chunk session dir {}: {}", dir, ex.getMessage());
                }
            });
        } catch (IOException ex) {
            log.warn("Failed to list chunk sessions: {}", ex.getMessage());
        }
    }

    /** Drops every in-progress upload session of [ownerId] (account erasure). */
    public void deleteSessionsOwnedBy(UUID ownerId) {
        Path root = sessionsRoot();
        try (Stream<Path> stream = Files.list(root)) {
            stream.filter(Files::isDirectory).forEach(dir -> {
                try {
                    if (!Files.isRegularFile(dir.resolve(SESSION_FILE))) return;
                    if (ownerId.equals(readSessionState(dir).ownerId())) {
                        deleteDirectory(dir);
                    }
                } catch (Exception ex) {
                    log.warn("Failed to erase chunk session dir {}: {}", dir, ex.getMessage());
                }
            });
        } catch (IOException ex) {
            log.warn("Failed to list chunk sessions for erasure: {}", ex.getMessage());
        }
    }

    private ChunkUploadPersistedState loadSessionOrThrow(UUID uploadId) {
        Path dir = sessionDir(uploadId);
        if (!Files.isRegularFile(dir.resolve(SESSION_FILE))) {
            throw new ResourceNotFoundException("Chunk upload", "id", uploadId);
        }
        return readSessionState(dir);
    }

    private void assertOwner(ChunkUploadPersistedState session, UUID authenticatedUserId) {
        if (!session.ownerId().equals(authenticatedUserId)) {
            throw new AccessDeniedException("Not owner of this upload session");
        }
    }

    private Path sessionsRoot() {
        Path root = storageProperties.tempDir().toAbsolutePath().resolve(SESSIONS_DIRECTORY);
        try {
            PrivateDirectory.ensure(root);
        } catch (IOException ex) {
            throw new StorageException("Failed to create chunk sessions root: " + root, ex);
        }
        return root;
    }

    private Path sessionDir(UUID uploadId) {
        return sessionsRoot().resolve(uploadId.toString());
    }

    /**
     * The data keeps the original file name, because the media type is detected by extension. It has its own
     * directory so that no name can clash with the session file.
     */
    private static Path dataPath(Path sessionDir, String fileName) {
        return sessionDir.resolve(DATA_DIRECTORY).resolve(fileName);
    }

    private int resolvePartSizeBytes(Integer requested) {
        int base = requested != null ? requested : chunkDefaultPartSizeBytes;
        return Math.max(chunkMinPartSizeBytes, Math.min(chunkMaxPartSizeBytes, base));
    }

    private void writeSessionState(Path sessionDir, ChunkUploadPersistedState state) {
        Path tmp = sessionDir.resolve(SESSION_FILE + ".tmp");
        Path path = sessionDir.resolve(SESSION_FILE);
        try {
            SESSION_JSON.writeValue(tmp.toFile(), state);
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            throw new StorageException("Failed to persist chunk session", ex);
        }
    }

    private ChunkUploadPersistedState readSessionState(Path sessionDir) {
        Path path = sessionDir.resolve(SESSION_FILE);
        return SESSION_JSON.readValue(path.toFile(), ChunkUploadPersistedState.class);
    }

    private void rollbackPartialChunk(Path dataPath, long confirmedBefore) {
        try {
            if (!Files.exists(dataPath)) {
                return;
            }
            try (FileChannel ch = FileChannel.open(dataPath, StandardOpenOption.WRITE)) {
                ch.truncate(confirmedBefore);
            }
        } catch (IOException ex) {
            log.warn("Failed to roll back partial chunk file {}: {}", dataPath, ex.getMessage());
        }
    }

    private long copyExactStream(InputStream in, OutputStream out, long exactBytes) throws IOException {
        byte[] buf = new byte[8192];
        long total = 0;
        while (total < exactBytes) {
            int toRead = (int) Math.min(buf.length, exactBytes - total);
            int r = in.read(buf, 0, toRead);
            if (r < 0) {
                return total;
            }
            out.write(buf, 0, r);
            total += r;
        }
        return total;
    }

    private static void deleteDirectory(Path directory) {
        try {
            FileSystemUtils.deleteRecursively(directory);
        } catch (IOException ex) {
            throw new StorageException("Failed to delete directory: " + directory, ex);
        }
    }
}
