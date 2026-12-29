package com.r16a.r16a_cloud.storage;

import com.r16a.r16a_cloud.exception.ResourceNotFoundException;

/**
 * The message contains the storage key: log it, but do not send it to clients.
 */
public class StoredObjectNotFoundException extends ResourceNotFoundException {

    public StoredObjectNotFoundException(String key) {
        super("Stored object", "key", key);
    }
}
