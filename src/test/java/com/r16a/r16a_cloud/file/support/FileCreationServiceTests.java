package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.file.NewFile;
import com.r16a.r16a_cloud.photo.PhotoService;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.user.User;
import com.r16a.r16a_cloud.user.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

/**
 * Covers what happens to the stored object when the database fails at each step.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FileCreationServiceTests {

    @Mock
    private FileRepository fileRepository;
    @Mock
    private UserService userService;
    @Mock
    private FileEventRecorder fileEventRecorder;
    @Mock
    private ThumbnailService thumbnailService;
    @Mock
    private MediaDateExtractor mediaDateExtractor;
    @Mock
    private PhotoService photoService;
    @Mock
    private PlatformTransactionManager transactionManager;

    @TempDir
    private Path storageRoot;
    @TempDir
    private Path sourceDirectory;

    private final User owner = User.builder().id(UUID.randomUUID()).build();
    private final NewFile newFile = new NewFile(owner.getId(), null, "notes.txt", null, null, null);
    private Path source;
    private FileCreationService service;

    @BeforeEach
    void setUp() throws IOException {
        source = Files.writeString(sourceDirectory.resolve("notes.txt"), "content");
        when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(userService.findUserByIdOrThrow(owner.getId())).thenReturn(owner);
        when(userService.findUsersByIdsOrThrow(any())).thenReturn(new HashSet<>());
        when(fileRepository.save(any(File.class))).thenAnswer(invocation -> invocation.getArgument(0));
        service = new FileCreationService(fileRepository, userService,
                new FileLocationPolicy(fileRepository, "/uploads"), fileEventRecorder, thumbnailService,
                mediaDateExtractor, photoService, new LocalFileStorage(storageRoot),
                new TransactionTemplate(transactionManager));
    }

    @Test
    void successfulCreationKeepsTheObject() throws IOException {
        service.createFile(newFile, source);

        assertEquals(1, storedObjects());
    }

    @Test
    void objectIsRemovedWhenNoTransactionCanBeOpened() throws IOException {
        when(transactionManager.getTransaction(any())).thenThrow(new CannotCreateTransactionException("no connection"));

        assertThrows(CannotCreateTransactionException.class, () -> service.createFile(newFile, source));

        assertEquals(0, storedObjects());
    }

    @Test
    void objectIsRemovedWhenTheCommitFails() throws IOException {
        failCommit();
        when(fileRepository.existsById(any())).thenReturn(false);

        assertThrows(TransactionSystemException.class, () -> service.createFile(newFile, source));

        assertEquals(0, storedObjects());
    }

    @Test
    void objectIsKeptWhenTheRowWasSavedDespiteAFailedCommit() throws IOException {
        failCommit();
        when(fileRepository.existsById(any())).thenReturn(true);

        assertThrows(TransactionSystemException.class, () -> service.createFile(newFile, source));

        assertEquals(1, storedObjects());
    }

    @Test
    void objectIsKeptWhenTheOutcomeOfTheCommitCannotBeChecked() throws IOException {
        failCommit();
        when(fileRepository.existsById(any())).thenThrow(new DataAccessResourceFailureException("no connection"));

        assertThrows(TransactionSystemException.class, () -> service.createFile(newFile, source));

        assertEquals(1, storedObjects());
    }

    @Test
    void objectIsKeptWhenOnlyTheCacheEvictionFails() throws IOException {
        doThrow(new IllegalStateException("cache is down")).when(photoService).evictYearsCache(owner.getId());

        assertThrows(IllegalStateException.class, () -> service.createFile(newFile, source));

        assertEquals(1, storedObjects());
    }

    @Test
    void missingSourceIsAStorageException() {
        assertThrows(StorageException.class,
                () -> service.createFile(newFile, sourceDirectory.resolve("missing.txt")));
    }

    private void failCommit() {
        doThrow(new TransactionSystemException("commit failed")).when(transactionManager).commit(any());
    }

    private long storedObjects() throws IOException {
        try (Stream<Path> paths = Files.walk(storageRoot)) {
            return paths.filter(Files::isRegularFile).count();
        }
    }
}
