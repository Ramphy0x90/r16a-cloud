package com.r16a.r16a_cloud.storage;

record ByteRange(long start, long endInclusive) {

    ByteRange {
        if (start < 0 || endInclusive < start) {
            throw new IllegalArgumentException("Invalid byte range: %d-%d".formatted(start, endInclusive));
        }
    }

    long length() {
        return endInclusive - start + 1;
    }

    String toHttpHeader() {
        return "bytes=%d-%d".formatted(start, endInclusive);
    }
}
