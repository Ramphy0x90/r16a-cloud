package com.r16a.r16a_cloud.storage;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfiguration {

    @Bean
    @ConditionalOnProperty(name = StorageProperties.TYPE, havingValue = StorageType.LOCAL_VALUE, matchIfMissing = true)
    public FileStorage localFileStorage(StorageProperties properties) {
        return new LocalFileStorage(properties.local().root());
    }

    @Bean
    @ConditionalOnProperty(name = StorageProperties.TYPE, havingValue = StorageType.S3_VALUE)
    public S3Client s3Client(StorageProperties properties) {
        return S3ClientFactory.create(properties.s3());
    }

    @Bean
    @ConditionalOnProperty(name = StorageProperties.TYPE, havingValue = StorageType.S3_VALUE)
    public FileStorage s3FileStorage(S3Client s3Client, StorageProperties properties) {
        return new S3FileStorage(s3Client, properties.s3().bucket());
    }
}
