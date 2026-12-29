package com.r16a.r16a_cloud.file;

import com.r16a.r16a_cloud.config.CacheConfig;
import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceAlreadyExistsException;
import com.r16a.r16a_cloud.exception.StorageException;
import com.r16a.r16a_cloud.file.dto.ChunkUploadInitRequest;
import com.r16a.r16a_cloud.file.dto.CreateFileRequest;
import com.r16a.r16a_cloud.file.dto.FileResponse;
import com.r16a.r16a_cloud.file.dto.UpdateFileRequest;
import com.r16a.r16a_cloud.file.support.ChunkedUploadService;
import com.r16a.r16a_cloud.file.support.DownloadTokenService;
import com.r16a.r16a_cloud.file.support.FileAccessPolicy;
import com.r16a.r16a_cloud.file.support.FileCreationService;
import com.r16a.r16a_cloud.file.support.FileEventRecorder;
import com.r16a.r16a_cloud.file.support.FileLocationPolicy;
import com.r16a.r16a_cloud.file.support.FileZipService;
import com.r16a.r16a_cloud.file.support.MediaDateExtractor;
import com.r16a.r16a_cloud.file.support.TemporaryFile;
import com.r16a.r16a_cloud.file.support.TemporaryFiles;
import com.r16a.r16a_cloud.file.support.ThumbnailService;
import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailSize;
import com.r16a.r16a_cloud.file.support.ThumbnailStore;
import com.r16a.r16a_cloud.photo.PhotoService;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.StorageProperties;
import com.r16a.r16a_cloud.storage.StorageType;
import com.r16a.r16a_cloud.storage.ThumbnailFormat;
import com.r16a.r16a_cloud.user.User;
import com.r16a.r16a_cloud.user.UserRepository;
import com.r16a.r16a_cloud.user.UserService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionImplementor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.handler.WebRequestHandlerInterceptorAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Runs the file operations with real transactions (H2) and a real storage. Not transactional itself, because what
 * happens after a commit or rollback is the point.
 */
@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({FileService.class, FileAccessPolicy.class, FileLocationPolicy.class, FileEventRecorder.class,
        FileCreationService.class, ChunkedUploadService.class, UserService.class, FileZipService.class,
        TemporaryFiles.class, ThumbnailStore.class,
        FileServiceStorageTests.StorageTestConfiguration.class})
class FileServiceStorageTests {

    private static final String CONTENT = "0123456789";
    private static final int LONGER_THAN_THE_COLUMN = 300;

    @TempDir
    static Path storageRoot;
    @TempDir
    static Path tempDir;

    @Autowired
    private FileService service;
    @Autowired
    private FileRepository fileRepository;
    @Autowired
    private UserRepository userRepository;
    @MockitoSpyBean
    private FileStorage storage;
    @Autowired
    private ChunkedUploadService chunkedUploadService;
    @Autowired
    private EntityManagerFactory entityManagerFactory;
    @Autowired
    private FileAccessPolicy fileAccessPolicy;
    @Autowired
    private TemporaryFiles temporaryFiles;
    @Autowired
    private CacheManager cacheManager;
    @Autowired
    private TransactionTemplate transaction;

    @MockitoBean
    private DownloadTokenService downloadTokenService;
    @MockitoBean
    private ThumbnailService thumbnailService;
    @MockitoBean
    private MediaDateExtractor mediaDateExtractor;
    @MockitoBean
    private PhotoService photoService;

    private User owner;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        owner = userRepository.save(User.builder().username(UUID.randomUUID().toString()).displayName("Owner").build());
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(owner, null, List.of()));
        OpenEntityManagerInViewInterceptor openInView = new OpenEntityManagerInViewInterceptor();
        openInView.setEntityManagerFactory(entityManagerFactory);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new FileController(service, thumbnailService, chunkedUploadService, null, fileAccessPolicy))
                .addInterceptors(new WebRequestHandlerInterceptorAdapter(openInView))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void uploadedFileCanBeDownloaded() throws Exception {
        FileResponse file = upload("notes.txt", null);

        assertTrue(storage.stat(key(file.id())).isPresent());
        assertEquals(CONTENT.length(), fileRepository.findById(file.id()).orElseThrow().getSizeBytes());
        download(file.id(), null)
                .andExpect(status().isOk())
                .andExpect(content().string(CONTENT))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/plain"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, CONTENT.length()))
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"));
    }

    @Test
    void uploadHoldsNoDatabaseConnectionWhileStoring() throws Exception {
        List<Boolean> connectedDuringPut = recordConnectionDuringPut();

        mockMvc.perform(MockMvcRequestBuilders.multipart("/api/fs/upload")
                        .file(multipart("notes.txt")).param("ownerId", owner.getId().toString()))
                .andExpect(status().isCreated());

        assertEquals(List.of(false), connectedDuringPut);
    }

    @Test
    void chunkedUploadHoldsNoDatabaseConnectionAndCanBeDownloaded() throws Exception {
        List<Boolean> connectedDuringPut = recordConnectionDuringPut();
        UUID uploadId = chunkedUploadService.initChunkedUpload(new ChunkUploadInitRequest(owner.getId(), null,
                "chunked.txt", CONTENT.length(), null, null, null, null), owner.getId()).uploadId();
        chunkedUploadService.uploadChunk(uploadId, owner.getId(),
                new ByteArrayInputStream(CONTENT.getBytes(StandardCharsets.UTF_8)));

        mockMvc.perform(post("/api/fs/upload/{id}/complete", uploadId)).andExpect(status().isCreated());

        assertEquals(List.of(false), connectedDuringPut);
        File file = fileRepository.findByOwnerId(owner.getId()).getFirst();
        download(file.getId(), null).andExpect(content().string(CONTENT));
    }

    @Test
    void uploadWithATakenNameIsRejectedAndRemovesItsObject() {
        upload("notes.txt", null);
        Set<Path> before = storedFiles();

        assertThrows(ResourceAlreadyExistsException.class, () -> upload("notes.txt", null));

        assertEquals(before, storedFiles());
    }

    @Test
    void uploadIntoAFileIsRejectedAndRemovesItsObject() {
        FileResponse notAFolder = upload("notes.txt", null);
        Set<Path> before = storedFiles();

        assertThrows(InvalidStorageRequestException.class, () -> upload("child.txt", notAFolder.id()));

        assertEquals(before, storedFiles());
    }

    @Test
    void rangeRequestReturnsOnlyThatPart() throws Exception {
        FileResponse file = upload("notes.txt", null);

        download(file.id(), "bytes=2-4")
                .andExpect(status().isPartialContent())
                .andExpect(content().string("234"))
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 2-4/10"))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 3));
        download(file.id(), "bytes=-3").andExpect(content().string("789"));
        download(file.id(), "bytes=7-").andExpect(content().string("789"));
        mockMvc.perform(get("/api/fs/{id}/download", file.id()).header(HttpHeaders.RANGE, "bytes=10-"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */10"));
    }

    @Test
    void downloadOfAMissingObjectFailsBeforeStreaming() {
        FileResponse file = upload("notes.txt", null);
        storage.delete(key(file.id()));

        assertThrows(StorageException.class, () -> service.downloadSingle(file.id(), owner.getId()));
    }

    @Test
    void createdEmptyFileCanBeDownloaded() throws Exception {
        FileResponse file = create("empty.txt", null, false);

        download(file.id(), null).andExpect(status().isOk()).andExpect(content().string(""));
    }

    @Test
    void foldersHaveNoObject() {
        FileResponse folder = create("folder", null, true);

        assertTrue(storage.stat(key(folder.id())).isEmpty());
    }

    @Test
    void deletingAFolderRemovesTheObjectsBelowItOnlyAfterTheCommit() {
        FileResponse folder = create("folder", null, true);
        FileResponse subfolder = create("subfolder", folder.id(), true);
        FileResponse child = upload("child.txt", folder.id());
        FileResponse grandchild = upload("grandchild.txt", subfolder.id());
        FileResponse sibling = upload("sibling.txt", null);

        transaction.executeWithoutResult(status -> {
            service.deleteFile(folder.id(), owner.getId());
            fileRepository.flush();
            assertTrue(storage.stat(key(child.id())).isPresent());
        });

        for (FileResponse deleted : List.of(folder, subfolder, child, grandchild)) {
            assertFalse(fileRepository.existsById(deleted.id()));
            assertTrue(storage.stat(key(deleted.id())).isEmpty());
        }
        assertTrue(storage.stat(key(sibling.id())).isPresent());
    }

    @Test
    void deletingAFolderRemovesTheThumbnailsBelowIt() {
        FileResponse folder = create("folder", null, true);
        FileResponse child = upload("child.jpg", folder.id());
        FileResponse sibling = upload("sibling.jpg", null);
        Cache cache = cacheManager.getCache(CacheConfig.THUMBNAILS);
        for (ThumbnailSize size : ThumbnailSize.values()) {
            for (UUID id : List.of(child.id(), sibling.id())) {
                cache.put(ThumbnailStore.cacheKey(id, size), "cached");
                for (ThumbnailFormat format : ThumbnailFormat.values()) {
                    storage.put(StorageKeys.thumbnail(id, size, format), InputStream.nullInputStream(), 0, "image/png");
                }
            }
        }

        service.deleteFile(folder.id(), owner.getId());

        for (ThumbnailSize size : ThumbnailSize.values()) {
            assertNull(cache.get(ThumbnailStore.cacheKey(child.id(), size)));
            assertNotNull(cache.get(ThumbnailStore.cacheKey(sibling.id(), size)));
            for (ThumbnailFormat format : ThumbnailFormat.values()) {
                assertTrue(storage.stat(StorageKeys.thumbnail(child.id(), size, format)).isEmpty());
                assertTrue(storage.stat(StorageKeys.thumbnail(sibling.id(), size, format)).isPresent());
            }
        }
    }

    @Test
    void folderIsDownloadedAsAZip() throws Exception {
        FileResponse folder = create("folder", null, true);
        FileResponse subfolder = create("subfolder", folder.id(), true);
        upload("notes.txt", subfolder.id());

        byte[] zip = download(folder.id(), null)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/zip"))
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "none"))
                .andReturn().getResponse().getContentAsByteArray();

        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            assertEquals("folder/subfolder/", in.getNextEntry().getName());
            assertEquals("folder/subfolder/notes.txt", in.getNextEntry().getName());
            assertEquals(CONTENT, new String(in.readAllBytes(), StandardCharsets.UTF_8));
            assertNull(in.getNextEntry());
        }
    }

    @Test
    void fileLoadedOutsideARequestCanBeCopiedToATempFile() throws IOException {
        // The metadata backfill runs without a session, where the owner is not loaded.
        File file = fileRepository.findById(upload("notes.txt", null).id()).orElseThrow();

        try (TemporaryFile temporary = temporaryFiles.download(file)) {
            assertEquals(CONTENT, Files.readString(temporary.path()));
        }
    }

    @Test
    void rolledBackDeleteKeepsTheObject() throws Exception {
        FileResponse file = upload("notes.txt", null);

        transaction.executeWithoutResult(status -> {
            service.deleteFile(file.id(), owner.getId());
            status.setRollbackOnly();
        });

        download(file.id(), null).andExpect(content().string(CONTENT));
    }

    @Test
    void movedAndRenamedFilesStayReadable() throws Exception {
        FileResponse source = create("source", null, true);
        FileResponse target = create("target", null, true);
        FileResponse child = upload("child.txt", source.id());

        // A "$" in the name is special in regex replacements.
        update(source.id(), "cash $1", target.id());
        update(child.id(), "renamed.txt", null);

        assertEquals(target.fsPath() + "/cash $1/renamed.txt",
                fileRepository.findById(child.id()).orElseThrow().getFsPath());
        download(child.id(), null).andExpect(status().isOk()).andExpect(content().string(CONTENT));
    }

    @Test
    void rowRejectedByTheDatabaseRemovesTheObject() {
        Set<Path> before = storedFiles();
        String tooLong = "x".repeat(LONGER_THAN_THE_COLUMN);

        assertThrows(DataIntegrityViolationException.class, () -> service.uploadFile(owner.getId(), null,
                multipart("notes.txt"), tooLong, null, null, owner.getId()));

        assertEquals(before, storedFiles());
        assertEquals(0, fileRepository.countByOwnerIdAndIsDirectoryFalse(owner.getId()));
    }

    @Test
    void namesThatLeaveTheirFolderAreRejected() {
        FileResponse folder = create("folder", null, true);

        for (String name : List.of("..", ".", "../other", "/etc")) {
            assertThrows(InvalidStorageRequestException.class, () -> create(name, folder.id(), true));
        }
    }

    @Test
    void rowsSavedWithoutAnIdStillGetOne() {
        File saved = fileRepository.save(
                File.builder().name("chunked.bin").fsPath("/chunked.bin").owner(owner).build());

        assertTrue(fileRepository.existsById(saved.getId()));
    }

    /** Whether the request's database session had a connection each time something was stored. */
    private List<Boolean> recordConnectionDuringPut() {
        List<Boolean> connected = new ArrayList<>();
        doAnswer(invocation -> {
            EntityManagerHolder holder =
                    (EntityManagerHolder) TransactionSynchronizationManager.getResource(entityManagerFactory);
            connected.add(holder.getEntityManager().unwrap(SessionImplementor.class)
                    .getJdbcCoordinator().getLogicalConnection().isPhysicallyConnected());
            return invocation.callRealMethod();
        }).when(storage).put(anyString(), any(), anyLong(), anyString());
        return connected;
    }

    private FileResponse upload(String name, UUID parentId) {
        return service.uploadFile(owner.getId(), parentId, multipart(name), null, null, null, owner.getId());
    }

    private FileResponse create(String name, UUID parentId, boolean isDirectory) {
        return service.createFile(
                new CreateFileRequest(name, null, owner.getId(), parentId, isDirectory, null, null), owner.getId());
    }

    private void update(UUID id, String name, UUID parentId) {
        service.updateFile(id, new UpdateFileRequest(name, null, parentId, null, null), owner.getId());
    }

    private ResultActions download(UUID id, String range) throws Exception {
        var request = get("/api/fs/{id}/download", id);
        if (range != null) {
            request.header(HttpHeaders.RANGE, range);
        }
        MvcResult started = mockMvc.perform(request).andReturn();
        return mockMvc.perform(asyncDispatch(started));
    }

    private String key(UUID fileId) {
        return StorageKeys.file(owner.getId(), fileId);
    }

    private static MockMultipartFile multipart(String name) {
        return new MockMultipartFile("file", name, null, CONTENT.getBytes(StandardCharsets.UTF_8));
    }

    private static Set<Path> storedFiles() {
        try (Stream<Path> paths = Files.walk(storageRoot)) {
            return Set.copyOf(paths.filter(Files::isRegularFile).toList());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @TestConfiguration
    static class StorageTestConfiguration {

        @Bean
        FileStorage fileStorage() {
            return new LocalFileStorage(storageRoot);
        }

        @Bean
        CacheManager cacheManager() {
            return new ConcurrentMapCacheManager(CacheConfig.THUMBNAILS);
        }

        @Bean
        StorageProperties storageProperties() {
            return new StorageProperties(StorageType.LOCAL, tempDir, null, null);
        }
    }
}
