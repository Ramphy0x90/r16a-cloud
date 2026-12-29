package com.r16a.r16a_cloud.storage;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class S3ObjectInputStreamTests {

    private static final int LENGTH = 10;

    private final AtomicBoolean aborted = new AtomicBoolean();

    @Test
    void closingEarlyDropsTheConnection() throws IOException {
        readAndClose(LENGTH - 1);

        assertTrue(aborted.get());
    }

    @Test
    void closingAfterTheLastByteKeepsTheConnection() throws IOException {
        readAndClose(LENGTH);

        assertFalse(aborted.get());
    }

    private void readAndClose(int byteCount) throws IOException {
        AbortableInputStream content = AbortableInputStream.create(
                new ByteArrayInputStream(new byte[LENGTH]), () -> aborted.set(true));
        GetObjectResponse response = GetObjectResponse.builder().contentLength((long) LENGTH).build();
        try (S3ObjectInputStream stream = new S3ObjectInputStream(new ResponseInputStream<>(response, content))) {
            assertEquals(byteCount, stream.readNBytes(byteCount).length);
        }
    }
}
