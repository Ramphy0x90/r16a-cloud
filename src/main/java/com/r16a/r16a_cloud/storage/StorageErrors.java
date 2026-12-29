package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;

final class StorageErrors {

    private StorageErrors() {
    }

    static ResourceNotFoundException objectNotFound(String key) {
        return new ResourceNotFoundException("Stored object", "key", key);
    }
}
