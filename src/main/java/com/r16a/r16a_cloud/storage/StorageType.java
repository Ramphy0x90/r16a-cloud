package com.r16a.r16a_cloud.storage;

public enum StorageType {
    LOCAL,
    S3;

    /** Property values, as constants because annotations cannot refer to the enum. */
    static final String LOCAL_VALUE = "local";
    static final String S3_VALUE = "s3";
}
