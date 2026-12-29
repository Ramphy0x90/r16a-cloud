package com.r16a.r16a_cloud.photo;

import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.file.support.MediaDateExtractor;
import com.r16a.r16a_cloud.file.support.TemporaryFiles;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.StorageProperties;
import com.r16a.r16a_cloud.storage.StorageType;
import com.r16a.r16a_cloud.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MediaMetadataBackfillServiceTests {

    @TempDir
    private Path storageRoot;
    @TempDir
    private Path tempDir;

    private final FileRepository fileRepository = mock(FileRepository.class);
    private final MediaDateExtractor mediaDateExtractor = mock(MediaDateExtractor.class);

    @Test
    void readsOneTempFileAtATimeAndRemovesIt() throws IOException {
        LocalFileStorage storage = new LocalFileStorage(storageRoot);
        TemporaryFiles temporaryFiles =
                new TemporaryFiles(new StorageProperties(StorageType.LOCAL, tempDir, null, null), storage);
        File dated = image();
        File missing = image();
        File broken = image();
        File undated = image();
        for (File file : List.of(dated, broken, undated)) {
            storage.put(StorageKeys.file(file.getOwner().getId(), file.getId()),
                    new ByteArrayInputStream(new byte[]{1}), 1, "image/jpeg");
        }
        when(fileRepository.findAllImageIdsMissingTakenAt())
                .thenReturn(List.of(broken.getId(), missing.getId(), undated.getId(), dated.getId()));
        Instant takenAt = Instant.parse("2020-01-01T00:00:00Z");
        when(mediaDateExtractor.extractOldestDate(any()))
                .thenAnswer(invocation -> {
                    assertThat(tempFiles()).isEqualTo(1);
                    throw new IllegalStateException("unreadable");
                })
                .thenReturn(null)
                .thenAnswer(invocation -> {
                    assertThat(tempFiles()).isEqualTo(1);
                    return takenAt;
                });

        new MediaMetadataBackfillService(fileRepository, mediaDateExtractor, temporaryFiles).backfillTakenAt();

        verify(fileRepository).updateTakenAt(dated.getId(), takenAt);
        verify(fileRepository, never()).updateTakenAt(eq(undated.getId()), any());
        assertThat(tempFiles()).isZero();
    }

    @Test
    void isOffUnlessEnabled() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(FileRepository.class, () -> fileRepository)
                .withBean(MediaDateExtractor.class, () -> mediaDateExtractor)
                .withBean(TemporaryFiles.class, () -> mock(TemporaryFiles.class))
                .withUserConfiguration(MediaMetadataBackfillService.class);

        runner.run(context -> assertThat(context).doesNotHaveBean(MediaMetadataBackfillService.class));
        runner.withPropertyValues("TAKEN_AT_BACKFILL_ENABLED=true")
                .run(context -> assertThat(context).hasSingleBean(MediaMetadataBackfillService.class));
    }

    private File image() {
        File file = File.builder().id(UUID.randomUUID()).name("photo.jpg")
                .owner(User.builder().id(UUID.randomUUID()).build()).build();
        when(fileRepository.findById(file.getId())).thenReturn(Optional.of(file));
        return file;
    }

    private long tempFiles() throws IOException {
        try (Stream<Path> paths = Files.walk(tempDir)) {
            return paths.filter(Files::isRegularFile).count();
        }
    }
}
