package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.StorageException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Keeps objects in an S3 bucket.
 */
public class S3FileStorage implements FileStorage {

    static final long MULTIPART_THRESHOLD_BYTES = 64L * 1024 * 1024;
    static final int MAX_KEYS_PER_DELETE = 1000;

    private static final String NO_SUCH_KEY = "NoSuchKey";

    private final S3Client client;
    private final String bucket;
    private final S3MultipartUploader multipartUploader;

    public S3FileStorage(S3Client client, String bucket) {
        this.client = client;
        this.bucket = bucket;
        this.multipartUploader = new S3MultipartUploader(client, bucket);
    }

    @Override
    public void put(String key, InputStream content, long contentLength, String contentType) {
        try {
            if (contentLength > MULTIPART_THRESHOLD_BYTES) {
                multipartUploader.upload(key, content, contentLength, contentType);
            } else {
                client.putObject(request -> request.bucket(bucket).key(key).contentType(contentType),
                        RequestBody.fromInputStream(content, contentLength));
            }
        } catch (SdkException | IOException | UncheckedIOException | IllegalStateException ex) {
            // The unchecked ones are the SDK failing to rewind the stream for a retry.
            throw new StorageException("Failed to store object: " + key, ex);
        }
    }

    @Override
    public InputStream open(String key) {
        return open(key, GetObjectRequest.builder());
    }

    @Override
    public InputStream openRange(String key, long start, long endInclusive) {
        ByteRange range = new ByteRange(start, endInclusive);
        return open(key, GetObjectRequest.builder().range(range.toHttpHeader()));
    }

    @Override
    public Optional<StoredObjectInfo> stat(String key) {
        try {
            HeadObjectResponse head = client.headObject(request -> request.bucket(bucket).key(key));
            return Optional.of(new StoredObjectInfo(head.contentLength(), head.contentType(), head.lastModified()));
        } catch (NoSuchKeyException ex) {
            return Optional.empty();
        } catch (SdkException ex) {
            throw new StorageException("Failed to read object metadata: " + key, ex);
        }
    }

    @Override
    public void delete(String key) {
        try {
            client.deleteObject(request -> request.bucket(bucket).key(key));
        } catch (SdkException ex) {
            throw new StorageException("Failed to delete object: " + key, ex);
        }
    }

    @Override
    public void deleteAll(Collection<String> keys) {
        List<String> allKeys = new ArrayList<>(keys);
        for (int from = 0; from < allKeys.size(); from += MAX_KEYS_PER_DELETE) {
            int to = Math.min(from + MAX_KEYS_PER_DELETE, allKeys.size());
            deleteBatch(allKeys.subList(from, to));
        }
    }

    @Override
    public void deletePrefix(String prefix) {
        String validPrefix = new KeyPrefix(prefix).value();
        try {
            client.listObjectsV2Paginator(request -> request.bucket(bucket).prefix(validPrefix))
                    .forEach(page -> deleteAll(page.contents().stream().map(S3Object::key).toList()));
        } catch (SdkException ex) {
            throw new StorageException("Failed to list objects under: " + prefix, ex);
        }
    }

    private InputStream open(String key, GetObjectRequest.Builder request) {
        try {
            return new S3ObjectInputStream(client.getObject(request.bucket(bucket).key(key).build()));
        } catch (NoSuchKeyException ex) {
            throw new StoredObjectNotFoundException(key);
        } catch (SdkException ex) {
            throw new StorageException("Failed to read object: " + key, ex);
        }
    }

    private void deleteBatch(List<String> keys) {
        List<ObjectIdentifier> objects = keys.stream()
                .map(key -> ObjectIdentifier.builder().key(key).build())
                .toList();
        DeleteObjectsResponse response;
        try {
            response = client.deleteObjects(request -> request
                    .bucket(bucket)
                    .delete(delete -> delete.objects(objects).quiet(true)));
        } catch (SdkException ex) {
            throw new StorageException("Failed to delete a batch of %d objects".formatted(keys.size()), ex);
        }
        requireNoErrors(response.errors());
    }

    /**
     * Unlike AWS, Garage reports keys that do not exist as errors.
     */
    private static void requireNoErrors(List<S3Error> errors) {
        List<S3Error> failures = errors.stream()
                .filter(error -> !NO_SUCH_KEY.equals(error.code()))
                .toList();
        if (!failures.isEmpty()) {
            S3Error first = failures.getFirst();
            throw new StorageException("Failed to delete %d objects, first: %s (%s)"
                    .formatted(failures.size(), first.key(), first.code()));
        }
    }
}
