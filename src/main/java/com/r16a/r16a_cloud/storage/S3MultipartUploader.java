package com.r16a.r16a_cloud.storage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.ContentStreamProvider;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.UploadPartResponse;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Uploads one stream as sequential parts. Each part is held in memory so the SDK can retry it.
 */
@Slf4j
@RequiredArgsConstructor
class S3MultipartUploader {

    private static final long DEFAULT_PART_SIZE_BYTES = 16L * 1024 * 1024;
    private static final int MAX_PARTS = 10_000;
    private static final String PART_CONTENT_TYPE = "application/octet-stream";

    private final S3Client client;
    private final String bucket;

    void upload(String key, InputStream content, long contentLength, String contentType) throws IOException {
        String uploadId = client.createMultipartUpload(request -> request
                .bucket(bucket).key(key).contentType(contentType)).uploadId();
        try {
            List<CompletedPart> parts = uploadParts(key, uploadId, content, contentLength);
            client.completeMultipartUpload(request -> request
                    .bucket(bucket).key(key).uploadId(uploadId)
                    .multipartUpload(upload -> upload.parts(parts)));
        } catch (IOException | RuntimeException ex) {
            abort(key, uploadId);
            throw ex;
        }
    }

    static int partSize(long contentLength) {
        return Math.toIntExact(Math.max(DEFAULT_PART_SIZE_BYTES, Math.ceilDiv(contentLength, MAX_PARTS)));
    }

    private List<CompletedPart> uploadParts(String key, String uploadId, InputStream content, long contentLength)
            throws IOException {
        int partSize = partSize(contentLength);
        List<CompletedPart> parts = new ArrayList<>();
        long remaining = contentLength;
        while (remaining > 0) {
            int length = (int) Math.min(partSize, remaining);
            byte[] bytes = content.readNBytes(length);
            if (bytes.length < length) {
                throw new EOFException("Content is shorter than the declared length");
            }
            parts.add(uploadPart(key, uploadId, parts.size() + 1, bytes));
            remaining -= length;
        }
        return parts;
    }

    private CompletedPart uploadPart(String key, String uploadId, int partNumber, byte[] bytes) {
        RequestBody body = RequestBody.fromContentProvider(
                ContentStreamProvider.fromByteArrayUnsafe(bytes), bytes.length, PART_CONTENT_TYPE);
        UploadPartResponse response = client.uploadPart(request -> request
                .bucket(bucket).key(key).uploadId(uploadId).partNumber(partNumber), body);
        return CompletedPart.builder().partNumber(partNumber).eTag(response.eTag()).build();
    }

    private void abort(String key, String uploadId) {
        try {
            client.abortMultipartUpload(request -> request.bucket(bucket).key(key).uploadId(uploadId));
        } catch (SdkException ex) {
            log.warn("Failed to abort multipart upload of {}: {}", key, ex.getMessage());
        }
    }
}
