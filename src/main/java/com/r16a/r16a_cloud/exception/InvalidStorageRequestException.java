package com.r16a.r16a_cloud.exception;

/**
 * The request itself cannot be fulfilled. Unlike any other {@link StorageException} the message is shown to the
 * client, so it must not contain storage keys, paths or ids.
 */
public class InvalidStorageRequestException extends StorageException {

    public InvalidStorageRequestException(String message) {
        super(message);
    }
}
