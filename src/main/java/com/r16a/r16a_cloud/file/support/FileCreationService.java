package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileEventType;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.file.NewFile;
import com.r16a.r16a_cloud.file.Visibility;
import com.r16a.r16a_cloud.file.dto.FileResponse;
import com.r16a.r16a_cloud.photo.PhotoService;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.user.User;
import com.r16a.r16a_cloud.user.UserService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Creates files and folders. Content is stored first, without a transaction, then the row is checked and saved in a
 * short one: an orphan object is harmless, a row without content is not.
 *
 * <p>Do not query the database before the content is stored. With "open session in view" the first query of a
 * request keeps its connection until the request ends, so it would be held for the whole upload.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileCreationService {

    private final FileRepository fileRepository;
    private final UserService userService;
    private final FileLocationPolicy fileLocationPolicy;
    private final FileEventRecorder fileEventRecorder;
    private final ThumbnailService thumbnailService;
    private final MediaDateExtractor mediaDateExtractor;
    private final PhotoService photoService;
    private final FileStorage fileStorage;
    private final TransactionTemplate transaction;

    public FileResponse createFolder(NewFile newFile) {
        File folder = File.builder().id(UUID.randomUUID()).isDirectory(true).build();
        return transaction.execute(status -> save(folder, newFile));
    }

    public FileResponse createEmptyFile(NewFile newFile) {
        File file = File.builder().id(UUID.randomUUID()).build();
        return storeAndSave(file, newFile, InputStream.nullInputStream());
    }

    /**
     * @param source local file with the content; its extension must match the name, as it decides the media type
     */
    public FileResponse createFile(NewFile newFile, Path source) {
        try (InputStream content = Files.newInputStream(source)) {
            File file = File.builder()
                    .id(UUID.randomUUID())
                    .sizeBytes(Files.size(source))
                    .blurHash(thumbnailService.computeBlurHash(source))
                    .takenAt(mediaDateExtractor.extractOldestDate(source))
                    .build();
            return storeAndSave(file, newFile, content);
        } catch (IOException ex) {
            throw new StorageException("Failed to read uploaded file: " + newFile.name(), ex);
        }
    }

    private FileResponse storeAndSave(File file, NewFile newFile, InputStream content) {
        String key = StorageKeys.file(newFile.ownerId(), file.getId());
        AtomicBoolean commitStarted = new AtomicBoolean();
        FileResponse response;
        try {
            fileStorage.put(key, content, file.getSizeBytes(), ContentTypes.ofFileName(newFile.name()));
            response = transaction.execute(status -> {
                FileResponse saved = save(file, newFile);
                commitStarted.set(true);
                return saved;
            });
        } catch (RuntimeException ex) {
            if (!commitStarted.get() || !mayBeSaved(file.getId())) {
                deleteOrphan(key);
            } else {
                log.error("The commit for object {} failed but its row may exist, so the object is kept", key);
            }
            throw ex;
        }
        photoService.evictYearsCache(newFile.ownerId());
        return response;
    }

    /**
     * Flushes, so that anything the database rejects fails here and not in the commit.
     */
    private FileResponse save(File file, NewFile newFile) {
        UUID ownerId = newFile.ownerId();
        User owner = userService.findUserByIdOrThrow(ownerId);
        File parent = fileLocationPolicy.requireParent(newFile.parentId(), ownerId);
        fileLocationPolicy.requireNameAvailable(newFile.name(), parent, ownerId);

        file.setName(newFile.name());
        file.setDescription(newFile.description());
        file.setFsPath(fileLocationPolicy.resolveLogicalPath(ownerId, parent, newFile.name()));
        file.setVisibility(newFile.visibility() != null ? newFile.visibility() : Visibility.PRIVATE);
        file.setParent(parent);
        file.setOwner(owner);
        file.setSharedWith(userService.findUsersByIdsOrThrow(newFile.sharedWithIds()));

        FileResponse response = FileResponse.from(fileRepository.save(file));
        fileEventRecorder.record(file, FileEventType.CREATED);
        fileRepository.flush();
        return response;
    }

    /**
     * A commit can succeed even though its confirmation got lost.
     */
    private boolean mayBeSaved(UUID fileId) {
        try {
            return fileRepository.existsById(fileId);
        } catch (RuntimeException ex) {
            log.warn("Could not check whether file {} was saved", fileId, ex);
            return true;
        }
    }

    private void deleteOrphan(String key) {
        try {
            fileStorage.delete(key);
        } catch (RuntimeException ex) {
            log.warn("Failed to delete object {} of a failed upload, it is now an orphan", key, ex);
        }
    }
}
