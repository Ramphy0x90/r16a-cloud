package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs against a real Garage bucket, and only when all GARAGE_IT_* variables are set.
 * GARAGE_IT_REGION is optional. Everything is written under a random prefix that is removed at the end.
 */
@EnabledIfEnvironmentVariable(named = S3FileStorageIT.ENDPOINT, matches = ".+")
@EnabledIfEnvironmentVariable(named = S3FileStorageIT.BUCKET, matches = ".+")
@EnabledIfEnvironmentVariable(named = S3FileStorageIT.ACCESS_KEY, matches = ".+")
@EnabledIfEnvironmentVariable(named = S3FileStorageIT.SECRET_KEY, matches = ".+")
class S3FileStorageIT {

    static final String ENDPOINT = "GARAGE_IT_ENDPOINT";
    static final String BUCKET = "GARAGE_IT_BUCKET";
    static final String ACCESS_KEY = "GARAGE_IT_ACCESS_KEY";
    static final String SECRET_KEY = "GARAGE_IT_SECRET_KEY";
    private static final String REGION = "GARAGE_IT_REGION";
    private static final String DEFAULT_REGION = "garage";

    private static final String PREFIX = "it-" + UUID.randomUUID() + "/";
    private static final String CONTENT_TYPE = "application/x-it";
    private static final int SMALL_BYTES = 1000;
    private static final int LARGE_BYTES = 70 * 1024 * 1024;
    private static final int BATCH_OBJECTS = 1200;

    private static String bucket;
    private static S3Client client;
    private static S3FileStorage storage;

    @BeforeAll
    static void connect() {
        bucket = System.getenv(BUCKET);
        client = S3ClientFactory.create(new S3StorageProperties(
                System.getenv(ENDPOINT),
                System.getenv().getOrDefault(REGION, DEFAULT_REGION),
                bucket,
                System.getenv(ACCESS_KEY),
                System.getenv(SECRET_KEY), false));
        storage = new S3FileStorage(client, bucket);
    }

    @AfterAll
    static void cleanUp() {
        try (S3Client closing = client) {
            storage.deleteAll(listKeys(PREFIX));
        }
    }

    @Test
    void smallObjectLifecycle() throws IOException {
        String key = PREFIX + "small";
        byte[] content = put(key, SMALL_BYTES);

        assertStored(key, content);

        storage.delete(key);
        storage.delete(key);
        assertTrue(storage.stat(key).isEmpty());
        assertThrows(ResourceNotFoundException.class, () -> storage.open(key));
    }

    @Test
    void largeObjectIsStoredWithMultipart() throws IOException {
        String key = PREFIX + "large";
        byte[] content = put(key, LARGE_BYTES);

        assertStored(key, content);
    }

    @Test
    void closingALargeDownloadEarlyLeavesTheClientUsable() throws IOException {
        String key = PREFIX + "abandoned";
        put(key, LARGE_BYTES);

        try (InputStream stream = storage.open(key)) {
            assertEquals(SMALL_BYTES, stream.readNBytes(SMALL_BYTES).length);
        }

        assertTrue(storage.stat(key).isPresent());
    }

    @Test
    void deleteAllRemovesMoreThanOneBatchAndIgnoresMissingKeys() {
        String batchPrefix = PREFIX + "batch/";
        List<String> keys = IntStream.range(0, BATCH_OBJECTS).mapToObj(i -> batchPrefix + i).toList();
        keys.forEach(key -> put(key, 1));
        assertEquals(BATCH_OBJECTS, listKeys(batchPrefix).size());

        storage.deleteAll(keys);
        storage.deleteAll(keys);

        assertTrue(listKeys(batchPrefix).isEmpty());
    }

    @Test
    void deletePrefixRemovesEveryPageAndNothingElse() {
        String prefix = PREFIX + "prefix/1/";
        String sibling = PREFIX + "prefix/10/file";
        IntStream.range(0, BATCH_OBJECTS).forEach(i -> put(prefix + i, 1));
        put(sibling, 1);

        storage.deletePrefix(prefix);
        storage.deletePrefix(prefix);

        assertTrue(listKeys(prefix).isEmpty());
        assertTrue(storage.stat(sibling).isPresent());
    }

    private static byte[] put(String key, int length) {
        byte[] content = new byte[length];
        new Random(length).nextBytes(content);
        storage.put(key, new ByteArrayInputStream(content), length, CONTENT_TYPE);
        return content;
    }

    private static void assertStored(String key, byte[] content) throws IOException {
        assertArrayEquals(content, read(storage.open(key)));

        int start = content.length / 2;
        assertArrayEquals(Arrays.copyOfRange(content, start, start + 100),
                read(storage.openRange(key, start, start + 99L)));

        StoredObjectInfo info = storage.stat(key).orElseThrow();
        assertEquals(content.length, info.size());
        assertEquals(CONTENT_TYPE, info.contentType());
        assertNotNull(info.lastModified());
    }

    private static byte[] read(InputStream content) throws IOException {
        try (content) {
            return content.readAllBytes();
        }
    }

    private static List<String> listKeys(String prefix) {
        return client.listObjectsV2Paginator(request -> request.bucket(bucket).prefix(prefix))
                .contents().stream().map(S3Object::key).toList();
    }
}
