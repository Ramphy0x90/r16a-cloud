package com.r16a.r16a_cloud.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class S3BucketVerifierTests {

    private static final String ENDPOINT = "http://garage:3900";
    private static final String BUCKET = "my-bucket";
    private static final String ACCESS_KEY = "my-access-key";
    private static final String SECRET_KEY = "my-secret-key";

    @Mock
    private S3Client client;

    @Test
    void passesWhenTheBucketAnswers() {
        verifier().verify();

        ArgumentCaptor<HeadBucketRequest> request = ArgumentCaptor.captor();
        verify(client).headBucket(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().overrideConfiguration().orElseThrow().apiCallTimeout()).isPresent();
    }

    @ParameterizedTest
    @CsvSource({"401, access denied", "403, access denied", "404, does not exist", "400, region",
            "503, unexpected response", "599, unexpected response"})
    void namesBucketEndpointAndReasonForAnErrorResponse(int status, String reason) {
        when(client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(status).build());

        expectFailure(reason, "HTTP " + status);
    }

    @Test
    void namesBucketAndEndpointWhenThereIsNoResponse() {
        when(client.headBucket(any(HeadBucketRequest.class)))
                .thenThrow(SdkClientException.create("Connection refused"));

        expectFailure("cannot be reached");
    }

    private void expectFailure(String... reasons) {
        assertThatIllegalStateException().isThrownBy(verifier()::verify)
                .withMessageContainingAll(BUCKET, ENDPOINT)
                .withMessageContainingAll(reasons)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(ACCESS_KEY, SECRET_KEY));
    }

    private S3BucketVerifier verifier() {
        return new S3BucketVerifier(client,
                new S3StorageProperties(ENDPOINT, "garage", BUCKET, ACCESS_KEY, SECRET_KEY, true));
    }
}
