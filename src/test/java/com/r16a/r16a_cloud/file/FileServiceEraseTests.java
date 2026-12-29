package com.r16a.r16a_cloud.file;

import com.r16a.r16a_cloud.file.support.ThumbnailService;
import com.r16a.r16a_cloud.photo.PhotoService;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FileServiceEraseTests {

    @Mock
    private FileRepository fileRepository;

    @Mock
    private FileEventRepository fileEventRepository;

    @Mock
    private ThumbnailService thumbnailService;

    @Mock
    private PhotoService photoService;

    @TempDir
    Path storageRoot;

    private FileStorage storage;

    private final User leaving = User.builder().id(UUID.randomUUID()).build();
    private final User friend = User.builder().id(UUID.randomUUID()).build();

    @BeforeEach
    void setUp() {
        storage = new LocalFileStorage(storageRoot);
    }

    private FileService service() {
        return new FileService(fileRepository, null, fileEventRepository, null, thumbnailService, null, photoService,
                null, storage, null, null, null, null);
    }

    private File file(User owner, String path, Set<User> sharedWith, Visibility visibility) {
        return File.builder()
                .id(UUID.randomUUID())
                .name(Path.of(path).getFileName().toString())
                .fsPath(path)
                .owner(owner)
                .sharedWith(new HashSet<>(sharedWith))
                .visibility(visibility)
                .build();
    }

    @Test
    void erasesOwnedFilesChildrenFirstAndLeavesOthersShares() {
        String root = "user_" + leaving.getId();
        File folder = file(leaving, root + "/docs", Set.of(), Visibility.PRIVATE);
        File child = file(leaving, root + "/docs/a.txt", Set.of(), Visibility.PRIVATE);
        File friendsFile = file(friend, "user_" + friend.getId() + "/x.jpg", Set.of(leaving), Visibility.SHARED);
        when(fileRepository.findAllSharedWithUser(leaving.getId())).thenReturn(List.of(friendsFile));
        when(fileRepository.findByOwnerId(leaving.getId())).thenReturn(List.of(folder, child));
        String childKey = StorageKeys.file(leaving.getId(), child.getId());
        String friendsKey = StorageKeys.file(friend.getId(), friendsFile.getId());
        storage.put(childKey, new ByteArrayInputStream(new byte[1]), 1, "text/plain");
        storage.put(friendsKey, new ByteArrayInputStream(new byte[1]), 1, "image/jpeg");
        // An orphan without a row, for example from an upload that failed half-way.
        String orphanKey = StorageKeys.file(leaving.getId(), UUID.randomUUID());
        storage.put(orphanKey, new ByteArrayInputStream(new byte[1]), 1, "text/plain");

        List<UUID> erased = service().eraseAllOwnedBy(leaving.getId());

        // The friend's file no longer lists them and falls back to private.
        assertTrue(friendsFile.getSharedWith().isEmpty());
        assertEquals(Visibility.PRIVATE, friendsFile.getVisibility());
        verify(fileRepository).save(friendsFile);

        InOrder order = inOrder(fileRepository);
        order.verify(fileRepository).delete(child);
        order.verify(fileRepository).delete(folder);
        verify(fileEventRepository).deleteByOwnerId(leaving.getId());
        verify(photoService).evictYearsCache(leaving.getId());

        assertEquals(Set.of(folder.getId(), child.getId()), Set.copyOf(erased));
        verify(thumbnailService).deleteThumbnailCache(folder.getId());
        verify(thumbnailService).deleteThumbnailCache(child.getId());
        // No transaction in this test, so storage is removed right away.
        assertTrue(storage.stat(childKey).isEmpty());
        assertTrue(storage.stat(friendsKey).isPresent());
        assertTrue(storage.stat(orphanKey).isEmpty());
    }
}
