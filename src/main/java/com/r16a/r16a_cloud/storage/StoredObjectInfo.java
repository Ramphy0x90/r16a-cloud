package com.r16a.r16a_cloud.storage;

import java.time.Instant;

public record StoredObjectInfo(long size, String contentType, Instant lastModified) {
}
