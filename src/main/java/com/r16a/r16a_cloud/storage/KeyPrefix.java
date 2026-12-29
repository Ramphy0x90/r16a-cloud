package com.r16a.r16a_cloud.storage;

/**
 * A key prefix that stands for a whole "directory". The trailing slash keeps {@code users/1} from also matching
 * {@code users/10}, and an empty prefix from matching everything.
 */
record KeyPrefix(String value) {

    private static final String SEPARATOR = "/";

    KeyPrefix {
        if (value == null || !value.endsWith(SEPARATOR) || value.startsWith(SEPARATOR)) {
            throw new IllegalArgumentException("A key prefix must be relative and end with a slash");
        }
    }
}
