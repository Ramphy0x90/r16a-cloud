package com.r16a.r16a_cloud.storage;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Loads the real application.properties, so its defaults are covered too.
 */
class StorageConfigurationTests {

    private static final String SECRET = "very-secret-value";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(StorageConfiguration.class);

    @Test
    void localIsTheDefault() {
        runner.run(context -> {
            assertThat(context).getBean(FileStorage.class).isInstanceOf(LocalFileStorage.class);
            assertThat(context).doesNotHaveBean(S3Client.class);
            assertThat(context).doesNotHaveBean(S3BucketVerifier.class);
            assertThat(context.getBean(StorageProperties.class).tempDir())
                    .isEqualTo(Path.of(System.getProperty("java.io.tmpdir")));
        });
    }

    @Test
    void s3IsUsedWhenConfigured() {
        runner.withPropertyValues("STORAGE_TYPE=s3", "S3_ENDPOINT=http://garage:3900", "S3_BUCKET=bucket",
                "S3_ACCESS_KEY=access", "S3_SECRET_KEY=" + SECRET, "S3_VERIFY_ON_STARTUP=false").run(context -> {
            assertThat(context).getBean(FileStorage.class).isInstanceOf(S3FileStorage.class);
            assertThat(context).doesNotHaveBean(S3BucketVerifier.class);
            StorageProperties properties = context.getBean(StorageProperties.class);
            assertThat(properties.s3().region()).isEqualTo("garage");
            assertThat(properties.toString()).doesNotContain(SECRET);
        });
    }

    @Test
    void startupFailsByDefaultWhenTheBucketCannotBeReached() throws IOException {
        String endpoint = "http://127.0.0.1:" + closedPort();
        runner.withPropertyValues("STORAGE_TYPE=s3", "S3_ENDPOINT=" + endpoint, "S3_BUCKET=my-bucket",
                "S3_ACCESS_KEY=my-access-key", "S3_SECRET_KEY=" + SECRET).run(context ->
                assertThat(context).getFailure()
                        .hasMessageContainingAll("my-bucket", endpoint, "cannot be reached")
                        .extracting(StorageConfigurationTests::stackTrace).asString()
                        .doesNotContain("my-access-key", SECRET));
    }

    @Test
    void startupFailsAndNamesEveryMissingS3Setting() {
        runner.withPropertyValues("STORAGE_TYPE=s3", "S3_BUCKET=bucket", "S3_SECRET_KEY=" + SECRET).run(context ->
                assertThat(context).getFailure().rootCause()
                        .hasMessageContainingAll("S3_ENDPOINT", "S3_ACCESS_KEY")
                        .hasMessageNotContainingAny("S3_BUCKET", "S3_REGION", "S3_SECRET_KEY", SECRET));
    }

    @Test
    void startupFailsWhenTheEndpointHasNoScheme() {
        runner.withPropertyValues("STORAGE_TYPE=s3", "S3_ENDPOINT=garage:3900", "S3_BUCKET=bucket",
                "S3_ACCESS_KEY=access", "S3_SECRET_KEY=" + SECRET).run(context ->
                assertThat(context).getFailure().rootCause().hasMessageContaining("http://"));
    }

    @Test
    void startupFailsForAnUnknownType() {
        runner.withPropertyValues("STORAGE_TYPE=ftp").run(context -> assertThat(context).hasFailed());
    }

    private static String stackTrace(Throwable failure) {
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        return trace.toString();
    }

    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
