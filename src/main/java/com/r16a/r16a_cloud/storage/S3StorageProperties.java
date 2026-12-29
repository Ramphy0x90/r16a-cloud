package com.r16a.r16a_cloud.storage;

import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

/**
 * @param verifyOnStartup whether to check at startup that the bucket can be used
 */
public record S3StorageProperties(
        String endpoint,
        String region,
        String bucket,
        String accessKey,
        String secretKey,
        @DefaultValue("true") boolean verifyOnStartup
) {

    private static final List<String> SUPPORTED_SCHEMES = List.of("http", "https");

    URI endpointUri() {
        return URI.create(endpoint);
    }

    void requireComplete() {
        List<String> missing = new ArrayList<>();
        addIfBlank(missing, endpoint, "app.storage.s3.endpoint (S3_ENDPOINT)");
        addIfBlank(missing, region, "app.storage.s3.region (S3_REGION)");
        addIfBlank(missing, bucket, "app.storage.s3.bucket (S3_BUCKET)");
        addIfBlank(missing, accessKey, "app.storage.s3.access-key (S3_ACCESS_KEY)");
        addIfBlank(missing, secretKey, "app.storage.s3.secret-key (S3_SECRET_KEY)");
        if (!missing.isEmpty()) {
            throw new IllegalStateException("app.storage.type=s3 but these settings are missing: "
                    + String.join(", ", missing));
        }
        if (!SUPPORTED_SCHEMES.contains(endpointUri().getScheme())) {
            throw new IllegalStateException(
                    "app.storage.s3.endpoint (S3_ENDPOINT) must start with http:// or https://, but is: " + endpoint);
        }
    }

    /**
     * Leaves the credentials out so they cannot end up in a log.
     */
    @Override
    public String toString() {
        return "S3StorageProperties[endpoint=%s, region=%s, bucket=%s]".formatted(endpoint, region, bucket);
    }

    private static void addIfBlank(List<String> missing, String value, String name) {
        if (!StringUtils.hasText(value)) {
            missing.add(name);
        }
    }
}
