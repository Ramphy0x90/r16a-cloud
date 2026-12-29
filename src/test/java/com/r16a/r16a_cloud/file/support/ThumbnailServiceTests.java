package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.config.CacheConfig;
import com.r16a.r16a_cloud.exception.InvalidStorageRequestException;
import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailPayload;
import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailSize;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.StorageProperties;
import com.r16a.r16a_cloud.storage.StorageType;
import com.r16a.r16a_cloud.storage.ThumbnailFormat;
import com.r16a.r16a_cloud.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ThumbnailServiceTests {

    private static final int MAX_DOWNLOADS = 1;

    @Mock
    private FileRepository fileRepository;
    @Mock
    private VideoFrameExtractor videoFrameExtractor;
    @Mock
    private HeicConverter heicConverter;

    @TempDir
    private Path storageRoot;
    @TempDir
    private Path tempDir;

    private final User owner = User.builder().id(UUID.randomUUID()).build();
    private LocalFileStorage storage;
    private ThumbnailService service;

    @BeforeEach
    void setUp() {
        storage = new LocalFileStorage(storageRoot);
        TemporaryFiles temporaryFiles =
                new TemporaryFiles(new StorageProperties(StorageType.LOCAL, tempDir, null, null), storage);
        ThumbnailStore store = new ThumbnailStore(storage, new ConcurrentMapCacheManager(CacheConfig.THUMBNAILS));
        service = new ThumbnailService(fileRepository, videoFrameExtractor, heicConverter, storage, temporaryFiles,
                store, MAX_DOWNLOADS);
        when(fileRepository.existsById(any())).thenReturn(true);
    }

    @Test
    void missGeneratesAndStoresTheThumbnail() throws IOException {
        File file = store("large.jpg", image("jpg"));

        ThumbnailPayload payload = service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL);

        BufferedImage thumbnail = ImageIO.read(new ByteArrayInputStream(payload.content()));
        assertEquals(200, Math.max(thumbnail.getWidth(), thumbnail.getHeight()));
        assertEquals("image/jpeg", payload.contentType());
        assertEquals(file.getUpdatedAt().toEpochMilli(), payload.lastModifiedEpochMs());
        String key = StorageKeys.thumbnail(file.getId(), ThumbnailSize.SMALL, ThumbnailFormat.JPG);
        try (var stored = storage.open(key)) {
            assertArrayEquals(payload.content(), stored.readAllBytes());
        }
    }

    @Test
    void hitNeedsNoSource() throws IOException {
        File file = store("large.jpg", image("jpg"));
        ThumbnailPayload generated = service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL);
        storage.delete(StorageKeys.file(owner.getId(), file.getId()));

        ThumbnailPayload stored = service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL);

        assertArrayEquals(generated.content(), stored.content());
        assertEquals(generated.contentType(), stored.contentType());
        assertEquals(generated.eTag(), stored.eTag());
    }

    @Test
    void migratedThumbnailWithoutAnImageTypeGetsTheTypeOfItsFormat() throws IOException {
        File file = store("large.jpg", image("jpg"));
        storage.put(StorageKeys.thumbnail(file.getId(), ThumbnailSize.SMALL, ThumbnailFormat.JPG),
                new ByteArrayInputStream(new byte[1]), 1, "application/octet-stream");

        assertEquals("image/jpeg", service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL).contentType());
    }

    @Test
    void heicSourceIsConvertedFromATempFileThatIsRemoved() throws IOException {
        File file = store("photo.heic", new byte[]{1, 2, 3});
        byte[] jpeg = image("jpg");
        when(heicConverter.convertToJpeg(any())).thenAnswer(invocation -> {
            Path source = invocation.getArgument(0);
            assertTrue(source.startsWith(tempDir));
            assertTrue(source.toString().endsWith(".heic"));
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(source));
            return jpeg;
        });

        ThumbnailPayload payload = service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL);

        assertEquals("image/jpeg", payload.contentType());
        // Named after the source type, like the thumbnails that existed before.
        assertTrue(storage.stat(StorageKeys.thumbnail(file.getId(), ThumbnailSize.SMALL, ThumbnailFormat.PNG))
                .isPresent());
        assertTempDirIsEmpty();
    }

    @Test
    void failedVideoFrameRemovesTheTempFileAndFreesTheSlot() throws IOException {
        File file = store("clip.mp4", new byte[]{1});
        when(videoFrameExtractor.extractFrame(any())).thenReturn(null);

        for (int attempt = 0; attempt <= MAX_DOWNLOADS; attempt++) {
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, file);
        }
        assertTempDirIsEmpty();
    }

    @Test
    void missingSourceRemovesTheTempFileAndFreesTheSlot() throws IOException {
        File file = store("clip.mp4", new byte[]{1});
        storage.delete(StorageKeys.file(owner.getId(), file.getId()));

        for (int attempt = 0; attempt <= MAX_DOWNLOADS; attempt++) {
            assertThrows(ResourceNotFoundException.class,
                    () -> service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL));
        }
        assertTempDirIsEmpty();
    }

    @Test
    void downloadsBeyondTheLimitAreRefusedButImagesStillWork() throws IOException {
        File video = store("clip.mp4", new byte[]{1});
        File secondVideo = store("second.mp4", new byte[]{1});
        File picture = store("large.jpg", image("jpg"));
        byte[] frame = image("png");
        when(videoFrameExtractor.extractFrame(any())).thenAnswer(invocation -> {
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE, secondVideo);
            service.downloadThumbnail(picture.getId(), ThumbnailSize.SMALL);
            return frame;
        });

        service.downloadThumbnail(video.getId(), ThumbnailSize.SMALL);
    }

    @Test
    void thumbnailOfAFileDeletedMeanwhileIsNotKept() throws IOException {
        File file = store("large.jpg", image("jpg"));
        when(fileRepository.existsById(file.getId())).thenReturn(false);

        service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL);

        assertTrue(storage.stat(StorageKeys.thumbnail(file.getId(), ThumbnailSize.SMALL, ThumbnailFormat.JPG))
                .isEmpty());
    }

    @Test
    void otherFilesAndFoldersAreRejected() {
        File text = store("notes.txt", new byte[]{1});
        File folder = store("folder", new byte[0]);
        folder.setDirectory(true);

        assertStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE, text);
        assertThrows(InvalidStorageRequestException.class,
                () -> service.downloadThumbnail(folder.getId(), ThumbnailSize.SMALL));
    }

    private void assertStatus(HttpStatus expected, File file) {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL));
        assertEquals(expected, ex.getStatusCode());
    }

    private void assertTempDirIsEmpty() throws IOException {
        try (Stream<Path> files = Files.list(tempDir)) {
            assertEquals(0, files.count());
        }
    }

    private File store(String name, byte[] content) {
        File file = File.builder().id(UUID.randomUUID()).name(name).owner(owner).updatedAt(Instant.now()).build();
        when(fileRepository.findById(file.getId())).thenReturn(Optional.of(file));
        storage.put(StorageKeys.file(owner.getId(), file.getId()), new ByteArrayInputStream(content), content.length,
                "application/octet-stream");
        return file;
    }

    private static byte[] image(String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1600, 900, BufferedImage.TYPE_INT_RGB), format, out);
        return out.toByteArray();
    }
}
