package com.r16a.r16a_cloud.storage;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * Exposes at most a given number of bytes of another stream and knows how many are left.
 */
class CountdownInputStream extends FilterInputStream {

    private static final int END_OF_STREAM = -1;

    private long remaining;

    CountdownInputStream(InputStream in, long length) {
        super(in);
        this.remaining = length;
    }

    long remaining() {
        return remaining;
    }

    @Override
    public int read() throws IOException {
        if (remaining <= 0) {
            return END_OF_STREAM;
        }
        int value = super.read();
        if (value != END_OF_STREAM) {
            remaining--;
        }
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        if (remaining <= 0) {
            return END_OF_STREAM;
        }
        int count = super.read(buffer, offset, (int) Math.min(length, remaining));
        if (count != END_OF_STREAM) {
            remaining -= count;
        }
        return count;
    }

    @Override
    public long skip(long count) throws IOException {
        long skipped = super.skip(Math.min(count, remaining));
        remaining -= skipped;
        return skipped;
    }

    @Override
    public int available() throws IOException {
        return (int) Math.min(super.available(), remaining);
    }

    @Override
    public boolean markSupported() {
        return false;
    }

    @Override
    public synchronized void mark(int readLimit) {
        // Not supported: a reset would invalidate the countdown.
    }

    @Override
    public synchronized void reset() throws IOException {
        throw new IOException("mark/reset not supported");
    }
}
