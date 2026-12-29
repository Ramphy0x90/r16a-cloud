package com.r16a.r16a_cloud.file;

import com.r16a.r16a_cloud.exception.ResourceAlreadyExistsException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.dto.*;
import com.r16a.r16a_cloud.file.support.DownloadTokenService;
import com.r16a.r16a_cloud.file.support.FileAccessPolicy;
import com.r16a.r16a_cloud.file.support.FileZipService;
import com.r16a.r16a_cloud.file.support.MediaDateExtractor;
import com.r16a.r16a_cloud.file.support.TemporaryUpload;
import com.r16a.r16a_cloud.file.support.ThumbnailService;
import com.r16a.r16a_cloud.photo.PhotoService;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.user.User;
import com.r16a.r16a_cloud.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.FileSystemUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

import static com.r16a.r16a_cloud.file.support.TransactionCallbacks.afterCommit;
import static com.r16a.r16a_cloud.file.support.TransactionCallbacks.afterRollback;

@Slf4j
@Service
@RequiredArgsConstructor
public class FileService {

    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final String OWNER_FOLDER_PREFIX = "user_";

    private final FileRepository fileRepository;
    private final UserRepository userRepository;
    private final FileEventRepository fileEventRepository;
    private final DownloadTokenService downloadTokenService;
    private final ThumbnailService thumbnailService;
    private final FileZipService fileZipService;
    private final MediaDateExtractor mediaDateExtractor;
    private final PhotoService photoService;
    private final FileAccessPolicy fileAccessPolicy;
    private final FileStorage fileStorage;

    @Value("${app.upload.path}")
    private String uploadRootPath;

    public FileResponse getFileById(UUID id, UUID requesterId) {
        return FileResponse.from(fileAccessPolicy.requireReadable(id, requesterId));
    }

    public Page<FileResponse> getFilesSharedWithUser(UUID userId, Pageable pageable) {
        if (!userRepository.existsById(userId)) {
            throw new ResourceNotFoundException("User", "id", userId);
        }

        return fileRepository.findFilesSharedWithUser(userId, pageable).map(FileResponse::from);
    }

    public DashboardResponse getDashboard(UUID ownerId, UUID requesterId) {
        FileAccessPolicy.requireSelf(ownerId, requesterId);
        if (!userRepository.existsById(ownerId)) {
            throw new ResourceNotFoundException("User", "id", ownerId);
        }

        long uploadedFiles = fileRepository.countByOwnerIdAndIsDirectoryFalse(ownerId);
        long usedStorageBytes = fileRepository.sumFileSizeBytesByOwnerId(ownerId);
        long sharedFiles = fileRepository.countSharedFilesByOwnerId(ownerId);
        long uploadedPhotos = fileRepository.countMediaByOwnerId(ownerId);
        List<RecentFileItemResponse> recentFiles = fileRepository
                .findTop5ByOwnerIdAndIsDirectoryFalseOrderByUpdatedAtDesc(ownerId)
                .stream()
                .map(RecentFileItemResponse::from)
                .toList();

        DashboardMetricsResponse metrics = new DashboardMetricsResponse(uploadedFiles, usedStorageBytes, sharedFiles, uploadedPhotos);
        return new DashboardResponse(metrics, recentFiles);
    }

    @Transactional
    public FileResponse createFile(CreateFileRequest request, UUID requesterId) {
        FileAccessPolicy.requireSelf(request.ownerId(), requesterId);
        User owner = userRepository.findById(request.ownerId())
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", request.ownerId()));

        File parent = resolveParentForOwner(request.parentId(), owner.getId());
        checkDuplicateNameForCreate(request.name(), parent, owner.getId());

        File file = File.builder()
                .id(UUID.randomUUID())
                .name(request.name())
                .description(request.description())
                .fsPath(resolveLogicalPath(owner.getId(), parent, request.name()))
                .isDirectory(request.isDirectory())
                .sizeBytes(0L)
                .visibility(request.visibility() != null ? request.visibility() : Visibility.PRIVATE)
                .parent(parent)
                .owner(owner)
                .sharedWith(resolveUsers(request.sharedWithIds()))
                .build();

        if (!file.isDirectory()) {
            storeContent(file, InputStream.nullInputStream());
        }
        return saveNew(file);
    }

    @Transactional
    public FileResponse uploadFile(
            UUID ownerId,
            UUID parentId,
            MultipartFile upload,
            String description,
            Visibility visibility,
            Set<UUID> sharedWithIds,
            UUID requesterId
    ) {
        FileAccessPolicy.requireSelf(ownerId, requesterId);
        User owner = userRepository.findById(ownerId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", ownerId));

        String fileName = sanitizeFilename(upload);
        File parent = resolveParentForOwner(parentId, ownerId);
        checkDuplicateNameForCreate(fileName, parent, ownerId);

        File file = File.builder()
                .id(UUID.randomUUID())
                .name(fileName)
                .description(description)
                .fsPath(resolveLogicalPath(ownerId, parent, fileName))
                .isDirectory(false)
                .sizeBytes(upload.getSize())
                .visibility(visibility != null ? visibility : Visibility.PRIVATE)
                .parent(parent)
                .owner(owner)
                .sharedWith(resolveUsers(sharedWithIds))
                .build();

        storeUpload(file, upload);
        FileResponse response = saveNew(file);
        photoService.evictYearsCache(ownerId);
        return response;
    }

    @Transactional
    public FileResponse updateFile(UUID id, UpdateFileRequest request, UUID requesterId) {
        File file = fileAccessPolicy.requireOwned(id, requesterId);
        String targetName = request.name() != null ? request.name() : file.getName();

        File targetParent = file.getParent();
        if (request.parentId() != null) {
            targetParent = resolveParentForOwner(request.parentId(), file.getOwner().getId());
            validateDirectoryMove(file, targetParent);
        }

        boolean locationChanged = !Objects.equals(targetName, file.getName())
                || !Objects.equals(
                targetParent != null ? targetParent.getId() : null,
                file.getParent() != null ? file.getParent().getId() : null
        );

        if (locationChanged) {
            checkDuplicateNameForUpdate(targetName, targetParent, file.getOwner().getId(), file.getId());
            changeLogicalPath(file, resolveLogicalPath(file.getOwner().getId(), targetParent, targetName));
        }

        if (request.name() != null) {
            file.setName(targetName);
        }

        if (request.description() != null) {
            file.setDescription(request.description());
        }

        if (request.parentId() != null) {
            file.setParent(targetParent);
        }

        if (request.visibility() != null) {
            file.setVisibility(request.visibility());
        }

        if (request.sharedWithIds() != null) {
            file.setSharedWith(resolveUsers(request.sharedWithIds()));
        }

        FileResponse response = FileResponse.from(fileRepository.save(file));
        recordEvent(file, FileEventType.UPDATED);
        return response;
    }

    @Transactional
    public FileResponse updateFileSharing(UUID id, UpdateFileSharingRequest request, UUID requesterId) {
        File file = fileAccessPolicy.requireOwned(id, requesterId);
        Set<User> sharedUsers = resolveUsers(request.sharedWithIds());
        file.setSharedWith(sharedUsers);
        applyVisibilityForSharing(file, sharedUsers);
        return FileResponse.from(fileRepository.save(file));
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(value = "thumbnails", key = "#id + ':small'"),
            @CacheEvict(value = "thumbnails", key = "#id + ':medium'")
    })
    public void deleteFile(UUID id, UUID requesterId) {
        File file = fileAccessPolicy.requireOwned(id, requesterId);
        photoService.evictYearsCache(file.getOwner().getId());
        recordEvent(file, FileEventType.DELETED);

        List<File> subtree = findSubtree(file);
        // Children go before their parents.
        subtree.reversed().forEach(fileRepository::delete);
        afterCommit(() -> {
            deleteObjects(subtree);
            thumbnailService.deleteThumbnailCache(id);
        });
    }

    /**
     * Erases every file [ownerId] owns and removes them from other users' share lists — the
     * file half of account deletion. Database rows go in the caller's transaction; the stored
     * objects and thumbnail files are deleted only after it commits, so a rollback never
     * leaves rows pointing at missing content. Returns the erased file ids.
     */
    @Transactional
    public List<UUID> eraseAllOwnedBy(UUID ownerId) {
        for (File shared : fileRepository.findAllSharedWithUser(ownerId)) {
            shared.getSharedWith().removeIf(user -> user.getId().equals(ownerId));
            applyVisibilityForSharing(shared, shared.getSharedWith());
            fileRepository.save(shared);
        }

        List<File> owned = fileRepository.findByOwnerId(ownerId);
        List<UUID> ids = owned.stream().map(File::getId).toList();
        // Deepest paths first: children go before their parents.
        owned.stream()
                .sorted(Comparator.comparingInt((File f) -> Path.of(f.getFsPath()).getNameCount()).reversed())
                .forEach(fileRepository::delete);
        fileEventRepository.deleteByOwnerId(ownerId);
        photoService.evictYearsCache(ownerId);

        afterCommit(() -> {
            deleteObjects(owned);
            deleteLegacyOwnerFolder(ownerId);
            ids.forEach(thumbnailService::deleteThumbnailCache);
        });
        return ids;
    }

    public DownloadPayload downloadSingle(UUID id, UUID requesterId) {
        return buildDownloadPayload(fileAccessPolicy.requireReadable(id, requesterId));
    }

    private DownloadPayload buildDownloadPayload(File file) {
        if (!file.isDirectory()) {
            return buildSingleFilePayload(file);
        }

        return DownloadPayload.zip(file.getName() + ".zip", fileZipService.zipFiles(List.of(file)));
    }

    public DownloadPayload downloadMultiple(List<UUID> ids, UUID requesterId) {
        if (ids == null || ids.isEmpty()) {
            throw new InvalidStorageRequestException("At least one file id is required for download.");
        }

        List<File> files = ids.stream()
                .map(id -> fileAccessPolicy.requireReadable(id, requesterId))
                .toList();
        if (files.size() == 1 && !files.get(0).isDirectory()) {
            return buildSingleFilePayload(files.get(0));
        }

        String zipName = "download_" + Instant.now().toEpochMilli() + ".zip";
        return DownloadPayload.zip(zipName, fileZipService.zipFiles(files));
    }

    private File findFileOrThrow(UUID id) {
        return fileRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("File", "id", id));
    }

    private File resolveParentForOwner(UUID parentId, UUID ownerId) {
        if (parentId == null) {
            return null;
        }

        File parent = findFileOrThrow(parentId);
        if (!ownerId.equals(parent.getOwner().getId())) {
            throw new ResourceNotFoundException("File", "id", parentId);
        }

        if (!parent.isDirectory()) {
            throw new InvalidStorageRequestException("Parent must be a directory.");
        }

        return parent;
    }

    private void checkDuplicateNameForCreate(String name, File parent, UUID ownerId) {
        boolean exists = parent != null
                ? fileRepository.existsByNameAndParentIdAndOwnerId(name, parent.getId(), ownerId)
                : fileRepository.existsByNameAndParentIsNullAndOwnerId(name, ownerId);

        if (exists) {
            throw new ResourceAlreadyExistsException("File", "name", name);
        }
    }

    private void checkDuplicateNameForUpdate(String name, File parent, UUID ownerId, UUID fileId) {
        boolean exists = parent != null
                ? fileRepository.existsByNameAndParentIdAndOwnerIdAndIdNot(name, parent.getId(), ownerId, fileId)
                : fileRepository.existsByNameAndParentIsNullAndOwnerIdAndIdNot(name, ownerId, fileId);

        if (exists) {
            throw new ResourceAlreadyExistsException("File", "name", name);
        }
    }

    private Set<User> resolveUsers(Set<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return new HashSet<>();
        }

        Set<User> users = new HashSet<>(userRepository.findAllById(userIds));
        if (users.size() != userIds.size()) {
            throw new ResourceNotFoundException("User", "ids", userIds);
        }

        return users;
    }

    private void applyVisibilityForSharing(File file, Set<User> sharedUsers) {
        if (!sharedUsers.isEmpty()) {
            file.setVisibility(Visibility.SHARED);
            return;
        }

        if (file.getVisibility() == Visibility.SHARED) {
            file.setVisibility(Visibility.PRIVATE);
        }
    }

    /**
     * Builds the path shown to users and kept in the database. Nothing is stored there.
     */
    private String resolveLogicalPath(UUID ownerId, File parent, String name) {
        Path folder = parent != null ? Path.of(parent.getFsPath()) : ownerRoot(ownerId);
        Path target = folder.resolve(name).normalize();

        if (!target.startsWith(folder) || target.equals(folder)) {
            throw new InvalidStorageRequestException("The name is not valid.");
        }

        return target.toString();
    }

    private Path ownerRoot(UUID ownerId) {
        return Path.of(uploadRootPath).resolve(OWNER_FOLDER_PREFIX + ownerId).normalize();
    }

    private void storeUpload(File file, MultipartFile upload) {
        try (TemporaryUpload temporary = new TemporaryUpload(upload, file.getName())) {
            file.setBlurHash(thumbnailService.computeBlurHash(temporary.path()));
            file.setTakenAt(mediaDateExtractor.extractOldestDate(temporary.path()));
            try (InputStream content = Files.newInputStream(temporary.path())) {
                storeContent(file, content);
            }
        } catch (IOException ex) {
            throw new StorageException("Failed to read uploaded file: " + file.getName(), ex);
        }
    }

    /**
     * Stores the object before the row exists: an orphan object is harmless, a row without content is not.
     */
    private void storeContent(File file, InputStream content) {
        String key = storageKey(file);
        afterRollback(() -> deleteOrphan(key));
        fileStorage.put(key, content, file.getSizeBytes(), contentTypeOf(file));
    }

    private FileResponse saveNew(File file) {
        FileResponse response = FileResponse.from(fileRepository.save(file));
        recordEvent(file, FileEventType.CREATED);
        return response;
    }

    private void deleteOrphan(String key) {
        try {
            fileStorage.delete(key);
        } catch (RuntimeException ex) {
            log.warn("Failed to delete object {} after a rollback, it is now an orphan", key, ex);
        }
    }

    /**
     * Runs after the rows are gone, so a failure only leaves orphans and must not fail the request.
     */
    private void deleteObjects(List<File> files) {
        List<String> keys = files.stream().filter(file -> !file.isDirectory()).map(FileService::storageKey).toList();
        try {
            fileStorage.deleteAll(keys);
        } catch (RuntimeException ex) {
            log.error("Failed to delete the objects of {} deleted files, some are now orphans", keys.size(), ex);
        }
    }

    /**
     * Account erasure must also cover content that chunked uploads still write to the old folder tree.
     */
    private void deleteLegacyOwnerFolder(UUID ownerId) {
        try {
            FileSystemUtils.deleteRecursively(ownerRoot(ownerId));
        } catch (IOException ex) {
            log.error("Failed to delete the upload folder of erased user {}", ownerId, ex);
        }
    }

    private static String storageKey(File file) {
        return StorageKeys.file(file.getOwner().getId(), file.getId());
    }

    /**
     * Detects the type by file extension only.
     */
    private static String contentTypeOf(File file) {
        try {
            String contentType = Files.probeContentType(Path.of(file.getName()));
            return contentType == null || contentType.isBlank() ? DEFAULT_CONTENT_TYPE : contentType;
        } catch (IOException ex) {
            throw new StorageException("Failed to detect the content type of: " + file.getName(), ex);
        }
    }

    private String sanitizeFilename(MultipartFile upload) {
        return sanitizeFilenameFromString(upload.getOriginalFilename());
    }

    private String sanitizeFilenameFromString(String originalName) {
        if (originalName == null || originalName.isBlank()) {
            throw new InvalidStorageRequestException("Uploaded file name is invalid.");
        }

        String fileName = Path.of(originalName).getFileName().toString().trim();
        if (fileName.isBlank()) {
            throw new InvalidStorageRequestException("Uploaded file name is invalid.");
        }

        return fileName;
    }

    /**
     * Returns the file and everything below it, parents before children.
     */
    private List<File> findSubtree(File root) {
        List<File> subtree = new ArrayList<>(List.of(root));
        for (int i = 0; i < subtree.size(); i++) {
            File file = subtree.get(i);
            if (file.isDirectory()) {
                subtree.addAll(fileRepository.findByParentId(file.getId()));
            }
        }
        return subtree;
    }

    private void changeLogicalPath(File file, String newPath) {
        String oldPath = file.getFsPath();
        file.setFsPath(newPath);
        if (file.isDirectory()) {
            updateDescendantPaths(file, oldPath, newPath);
        }
    }

    private void updateDescendantPaths(File directory, String oldPrefix, String newPrefix) {
        List<File> children = fileRepository.findByParentId(directory.getId());
        for (File child : children) {
            child.setFsPath(newPrefix + child.getFsPath().substring(oldPrefix.length()));
            fileRepository.save(child);
            if (child.isDirectory()) {
                updateDescendantPaths(child, oldPrefix, newPrefix);
            }
        }
    }

    private void validateDirectoryMove(File file, File targetParent) {
        if (targetParent == null) {
            return;
        }

        if (file.getId().equals(targetParent.getId())) {
            throw new InvalidStorageRequestException("Cannot move a directory into itself.");
        }

        if (!file.isDirectory()) {
            return;
        }

        File cursor = targetParent;
        while (cursor != null) {
            if (cursor.getId().equals(file.getId())) {
                throw new InvalidStorageRequestException("Cannot move a directory into one of its descendants.");
            }

            cursor = cursor.getParent();
        }
    }

    private DownloadPayload buildSingleFilePayload(File file) {
        String key = storageKey(file);
        // Checked up front: once streaming starts it is too late for an error response.
        if (fileStorage.stat(key).isEmpty()) {
            throw new StorageException("File content is unavailable: " + key);
        }

        return new DownloadPayload(
                file.getName(),
                contentTypeOf(file),
                streamContent(() -> fileStorage.open(key), key),
                file.getSizeBytes(),
                (start, endInclusive) -> streamContent(() -> fileStorage.openRange(key, start, endInclusive), key));
    }

    private static StreamingResponseBody streamContent(Supplier<InputStream> source, String key) {
        return outputStream -> {
            try (InputStream content = source.get()) {
                content.transferTo(outputStream);
            } catch (IOException ex) {
                throw new StorageException("Failed to stream object: " + key, ex);
            }
        };
    }

    // ── Download tokens ───────────────────────────────────────────────────────

    public String generateDownloadToken(UUID fileId, UUID requesterId) {
        fileAccessPolicy.requireReadable(fileId, requesterId);
        return downloadTokenService.generateToken(fileId, requesterId);
    }

    public DownloadPayload downloadByToken(String token) {
        // Re-checked so access revoked after the token was issued still applies.
        DownloadTokenService.TokenClaims claims = downloadTokenService.validateToken(token);
        return downloadSingle(claims.fileId(), claims.requesterId());
    }

    // ── File event changelog ──────────────────────────────────────────────────

    private void recordEvent(File file, FileEventType type) {
        try {
            FileEvent event = FileEvent.builder()
                    .ownerId(file.getOwner().getId())
                    .parentId(file.getParent() != null ? file.getParent().getId() : null)
                    .fileId(file.getId())
                    .fileName(file.getName())
                    .eventType(type)
                    .occurredAt(Instant.now())
                    .build();
            fileEventRepository.save(event);
        } catch (Exception ex) {
            log.warn("Failed to record file event for {} ({}): {}", file.getId(), type, ex.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public FileEventsResponse getEventsSince(UUID ownerId, long sinceEpochMs, int limit, UUID requesterId) {
        FileAccessPolicy.requireSelf(ownerId, requesterId);
        Instant since = Instant.ofEpochMilli(sinceEpochMs);
        Pageable p = PageRequest.of(0, Math.min(limit, 500));
        Slice<FileEvent> slice = fileEventRepository
                .findByOwnerIdAndOccurredAtGreaterThanOrderByOccurredAtAsc(ownerId, since, p);

        List<FileEventDto> events = slice.getContent().stream()
                .map(FileEventDto::from)
                .toList();

        long nextCursor = slice.getContent().isEmpty()
                ? sinceEpochMs
                : slice.getContent().get(slice.getContent().size() - 1).getOccurredAt().toEpochMilli();

        return new FileEventsResponse(events, nextCursor, slice.hasNext());
    }

    /**
     * Validator for a folder listing: changes whenever a child is added, removed (deleted or moved
     * out) or updated. {@code max(updatedAt)} alone missed removals.
     */
    public String getFolderETag(UUID ownerId, UUID parentId) {
        FolderVersion version = parentId != null
                ? fileRepository.findFolderVersion(ownerId, parentId)
                : fileRepository.findRootFolderVersion(ownerId);
        Instant maxUpdatedAt = version.maxUpdatedAt() != null ? version.maxUpdatedAt() : Instant.EPOCH;
        return "\"" + ownerId + ":" + (parentId != null ? parentId : "root") + ":"
                + version.childCount() + ":" + maxUpdatedAt.toEpochMilli() + "\"";
    }
}
