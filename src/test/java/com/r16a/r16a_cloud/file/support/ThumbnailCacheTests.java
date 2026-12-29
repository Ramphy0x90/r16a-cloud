package com.r16a.r16a_cloud.file.support;

import com.r16a.r16a_cloud.config.CacheConfig;
import com.r16a.r16a_cloud.file.File;
import com.r16a.r16a_cloud.file.FileRepository;
import com.r16a.r16a_cloud.file.support.ThumbnailService.ThumbnailSize;
import com.r16a.r16a_cloud.storage.FileStorage;
import com.r16a.r16a_cloud.storage.LocalFileStorage;
import com.r16a.r16a_cloud.storage.StorageKeys;
import com.r16a.r16a_cloud.storage.ThumbnailFormat;
import com.r16a.r16a_cloud.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Runs the thumbnail service behind Spring's cache proxy.
 */
class ThumbnailCacheTests {

    private static final byte[] THUMBNAIL = {1, 2, 3};

    @TempDir
    private Path storageRoot;

    private final FileRepository fileRepository = mock(FileRepository.class);
    private final File file = File.builder().id(UUID.randomUUID()).name("photo.jpg")
            .owner(User.builder().id(UUID.randomUUID()).build()).updatedAt(Instant.now()).build();
    private final String key = StorageKeys.thumbnail(file.getId(), ThumbnailSize.SMALL, ThumbnailFormat.JPG);
    private FileStorage storage;
    private ApplicationContextRunner runner;

    @BeforeEach
    void setUp() {
        storage = new LocalFileStorage(storageRoot);
        storage.put(key, new ByteArrayInputStream(THUMBNAIL), THUMBNAIL.length, "image/jpeg");
        when(fileRepository.findById(file.getId())).thenReturn(Optional.of(file));
        runner = new ApplicationContextRunner()
                .withPropertyValues("app.thumbnail.max-concurrent-downloads=2")
                .withBean(FileRepository.class, () -> fileRepository)
                .withBean(FileStorage.class, () -> storage)
                .withBean(VideoFrameExtractor.class, () -> mock(VideoFrameExtractor.class))
                .withBean(HeicConverter.class, () -> mock(HeicConverter.class))
                .withBean(TemporaryFiles.class, () -> mock(TemporaryFiles.class))
                .withBean(ThumbnailStore.class)
                .withBean(ThumbnailService.class);
    }

    @Test
    void cachedThumbnailNeedsNeitherDatabaseNorStorageUntilItIsDeleted() {
        runner.withUserConfiguration(CachingConfiguration.class)
                .withBean(CacheManager.class, () -> new ConcurrentMapCacheManager(CacheConfig.THUMBNAILS))
                .run(context -> {
                    ThumbnailService service = context.getBean(ThumbnailService.class);
                    var cache = context.getBean(CacheManager.class).getCache(CacheConfig.THUMBNAILS);
                    String cacheKey = ThumbnailStore.cacheKey(file.getId(), ThumbnailSize.SMALL);

                    service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL);
                    storage.delete(key);
                    assertArrayEquals(THUMBNAIL,
                            service.downloadThumbnail(file.getId(), ThumbnailSize.SMALL).content());
                    verify(fileRepository, times(1)).findById(file.getId());
                    assertNotNull(cache.get(cacheKey));

                    context.getBean(ThumbnailStore.class).deleteAll(List.of(file.getId()));
                    assertNull(cache.get(cacheKey));
                });
    }

    @Test
    void thumbnailsWorkAndCanBeDeletedWhileRedisIsDown() throws IOException {
        int closedPort = closedPort();
        runner.withUserConfiguration(CacheConfig.class)
                .withBean(RedisConnectionFactory.class, () -> new LettuceConnectionFactory("127.0.0.1", closedPort))
                .run(context -> {
                    assertArrayEquals(THUMBNAIL, context.getBean(ThumbnailService.class)
                            .downloadThumbnail(file.getId(), ThumbnailSize.SMALL).content());

                    context.getBean(ThumbnailStore.class).deleteAll(List.of(file.getId()));
                    assertTrue(storage.stat(key).isEmpty());
                });
    }

    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    @Configuration
    @EnableCaching
    static class CachingConfiguration {
    }
}
