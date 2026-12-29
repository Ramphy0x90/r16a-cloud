package com.r16a.r16a_cloud.file.support;

/**
 * @param storageKey null for a folder
 */
record ZipItem(String entryName, String storageKey) {

    boolean isFolder() {
        return storageKey == null;
    }
}
