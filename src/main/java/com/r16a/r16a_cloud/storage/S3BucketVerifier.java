package com.r16a.r16a_cloud.storage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.time.Duration;

/**
 * Checks that the bucket exists and the access key may use it. It does not prove that writing is allowed.
 */
@Slf4j
@RequiredArgsConstructor
class S3BucketVerifier {

    /**
     * Covers all retries. Short enough to report the problem before a liveness probe stops the app.
     */
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final S3Client client;
    private final S3StorageProperties properties;

    void verify() {
        HeadBucketRequest request = HeadBucketRequest.builder()
                .bucket(properties.bucket())
                .overrideConfiguration(override -> override.apiCallTimeout(TIMEOUT))
                .build();
        try {
            client.headBucket(request);
        } catch (S3Exception ex) {
            throw failure(describe(ex.statusCode()), ex);
        } catch (SdkException ex) {
            throw failure("the endpoint cannot be reached", ex);
        }
        log.info("S3 bucket '{}' at {} is available", properties.bucket(), properties.endpoint());
    }

    private IllegalStateException failure(String reason, SdkException cause) {
        return new IllegalStateException("Cannot use S3 bucket '%s' at %s: %s"
                .formatted(properties.bucket(), properties.endpoint(), reason), cause);
    }

    /**
     * Goes by the status alone, because a HEAD response has no body with an error code.
     */
    private static String describe(int statusCode) {
        return switch (HttpStatus.resolve(statusCode)) {
            case UNAUTHORIZED, FORBIDDEN -> "access denied, check the access key, the secret key and the permissions "
                    + "of the key on this bucket (HTTP %d)".formatted(statusCode);
            case NOT_FOUND -> "the bucket does not exist (HTTP %d)".formatted(statusCode);
            case BAD_REQUEST -> "the request was rejected, check the region (HTTP %d)".formatted(statusCode);
            case null, default -> "unexpected response (HTTP %d)".formatted(statusCode);
        };
    }
}
