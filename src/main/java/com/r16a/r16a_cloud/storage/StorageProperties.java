package com.r16a.r16a_cloud.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.file.Path;

/**
 * @param tempDir local scratch space for unfinished uploads and temporary copies, whatever the storage type
 */
@ConfigurationProperties(StorageProperties.PREFIX)
public record StorageProperties(
        @DefaultValue(StorageType.LOCAL_VALUE) StorageType type,
        Path tempDir,
        @DefaultValue LocalStorageProperties local,
        @DefaultValue S3StorageProperties s3
) {

    static final String PREFIX = "app.storage";
    static final String TYPE = PREFIX + ".type";
    static final String S3_VERIFY_ON_STARTUP = PREFIX + ".s3.verify-on-startup";

    public StorageProperties {
        if (type == StorageType.S3) {
            s3.requireComplete();
        }
    }
}
